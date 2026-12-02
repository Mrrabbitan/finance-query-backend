package cn.tower.finance.query;

import cn.tower.finance.api.ApiException;
import cn.tower.finance.catalog.CatalogService;
import cn.tower.finance.execution.AssetDataGateway;
import cn.tower.finance.execution.OriginalSystemTaskPort;
import cn.tower.finance.identity.Actor;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
public class QueryService {
    // These identify the one parameterized IF02 implementation registered by this build.
    private static final String SUPPORTED_TEMPLATE_KEY = "asset-card-original-value";
    private static final String SUPPORTED_TEMPLATE_VERSION = "1.0.0";
    private final QueryRepository repository;
    private final CatalogService catalog;
    private final AssetDataGateway data;
    private final OriginalSystemTaskPort tasks;
    private final ObjectMapper mapper;

    public QueryService(QueryRepository repository, CatalogService catalog,
                        AssetDataGateway data, OriginalSystemTaskPort tasks,
                        ObjectMapper mapper) {
        this.repository = repository;
        this.catalog = catalog;
        this.data = data;
        this.tasks = tasks;
        this.mapper = mapper;
    }

    public record Submission(QueryResponse response, int httpStatus, boolean replayed) {}

    public Submission submit(Actor actor, String idempotencyKey, QueryRequest input) {
        requireActor(actor);
        String key = text(idempotencyKey);
        if (!key.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IDEMPOTENCY_KEY",
                    "Idempotency-Key 必填，须为 1–128 位字母、数字或 . _ : -。");
        }
        QueryRequest request = normalize(input);
        authorizeLedger(actor, request.ledger(), null);
        String requestHash = hash(request);
        QueryRepository.Claim claim = repository.claim(actor.subject(), key, requestHash, request);
        QueryRepository.Row row = claim.row();
        if (!claim.created()) {
            authorizeLedger(actor, row.ledger(), row.id());
            if (!requestHash.equals(row.hash())) {
                repository.audit(row.id(), actor.subject(), "IDEMPOTENCY_CONFLICT",
                        "REJECTED", "IDEMPOTENCY_KEY_REUSED");
                throw new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED",
                        "同一幂等键已用于不同请求，请使用新的幂等键。");
            }
            if (row.status() == QueryStatus.RUNNING) {
                repository.audit(row.id(), actor.subject(), "QUERY_REPLAY_BLOCKED",
                        "RUNNING", "QUERY_IN_PROGRESS");
                QueryResponse pending = response(row, QueryStatus.RUNNING, null, List.of(),
                        "QUERY_IN_PROGRESS",
                        "该查询仍在运行或结果尚未确认；不会自动重跑，请回读查询状态。",
                        row.updatedAt());
                return new Submission(pending, HttpStatus.CONFLICT.value(), true);
            }
            repository.audit(row.id(), actor.subject(), "IDEMPOTENT_RESPONSE",
                    row.status().name(), "REPLAYED");
            return new Submission(repository.response(row), row.httpStatus(), true);
        }

        List<QueryResponse.Clarification> missing = clarifications(request);
        if (!missing.isEmpty()) {
            return finish(row, QueryStatus.NEEDS_CLARIFICATION, null, missing,
                    "NEEDS_CLARIFICATION", "请补充或确认固定查询条件，再使用新的幂等键提交。",
                    HttpStatus.OK);
        }

        try {
            var template = catalog.activeAssetTemplate();
            row = repository.bindTemplate(row, template.releaseId(), template.templateKey(),
                    template.templateVersion(), mapper.valueToTree(template.evidence()));
            if (template.releaseId() == null || template.releaseId().isBlank()
                    || !SUPPORTED_TEMPLATE_KEY.equals(template.templateKey())
                    || !SUPPORTED_TEMPLATE_VERSION.equals(template.templateVersion())) {
                return finish(row, QueryStatus.FAILED, null, List.of(),
                        "TEMPLATE_VERSION_UNSUPPORTED",
                        "已发布模板不在当前后端登记的执行契约内，未执行取数。",
                        HttpStatus.CONFLICT);
            }
            repository.audit(row.id(), actor.subject(), "EXECUTION_CONTRACT_VALIDATED",
                    "RUNNING", "VERSION_SUPPORTED");
            AssetDataGateway.AssetValue value;
            if (request.kind() == QueryKind.ASSET_CARD_TASK) {
                value = tasks.submitOriginalValueTask(request.ledger(), request.period(),
                        request.assetCode(), key);
            } else {
                var found = data.readOriginalValue(request.ledger(), request.period(),
                        request.assetCode());
                if (found.isEmpty()) {
                    return finish(row, QueryStatus.NO_DATA, null, List.of(),
                            "ASSET_NOT_FOUND", "授权范围和指定期间内未找到该资产。",
                            HttpStatus.NOT_FOUND);
                }
                value = found.orElseThrow();
            }
            if (value == null || value.originalValue() == null
                    || !request.assetCode().equals(value.assetCode())) {
                return finish(row, QueryStatus.FAILED, null, List.of(),
                        "RESULT_CONTRACT_INVALID", "取数结果不符合固定资产原值返回契约。",
                        HttpStatus.BAD_GATEWAY);
            }
            QueryResponse.Result result = new QueryResponse.Result(
                    value.assetCode(), value.originalValue(), value.source());
            return finish(row, QueryStatus.SUCCEEDED, result, List.of(),
                    "OK", "本地参考查询已完成；合成业务数据尚未经过客户金额对账。",
                    HttpStatus.CREATED);
        } catch (ApiException failure) {
            String message = failure.code().equals("IF09_NOT_CONFIGURED")
                    ? "原系统任务接口尚未配置，当前未执行任务调用。"
                    : "受控取数未完成，请按错误码核查平台配置、发布状态或权限。";
            return finish(row, QueryStatus.FAILED, null, List.of(),
                    failure.code(), message, failure.status());
        } catch (RuntimeException failure) {
            return finish(row, QueryStatus.FAILED, null, List.of(),
                    "QUERY_EXECUTION_FAILED", "受控查询未完成，未将失败结果标记为成功。",
                    HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    public QueryResponse get(Actor actor, UUID id) {
        requireActor(actor);
        QueryRepository.Row row = repository.find(id).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "QUERY_NOT_FOUND", "查询记录不存在。"));
        if (!actor.subject().equals(row.owner())) {
            repository.audit(id, actor.subject(), "QUERY_READ_DENIED",
                    "REJECTED", "QUERY_NOT_FOUND");
            throw new ApiException(HttpStatus.NOT_FOUND, "QUERY_NOT_FOUND", "查询记录不存在。");
        }
        authorizeLedger(actor, row.ledger(), row.id());
        repository.audit(id, actor.subject(), "QUERY_READ", row.status().name(), "AUTHORIZED");
        if (row.status() != QueryStatus.RUNNING) {
            return repository.response(row);
        }
        return response(row, QueryStatus.RUNNING, null, List.of(), "QUERY_IN_PROGRESS",
                "查询仍在运行或执行结果尚未确认；服务不会自动重跑。", row.updatedAt());
    }

    private Submission finish(QueryRepository.Row row, QueryStatus status,
                              QueryResponse.Result result,
                              List<QueryResponse.Clarification> clarifications,
                              String code, String message, HttpStatus httpStatus) {
        QueryResponse response = response(row, status, result, clarifications, code, message,
                Instant.now());
        repository.finish(row, response, httpStatus.value());
        return new Submission(response, httpStatus.value(), false);
    }

    private QueryResponse response(QueryRepository.Row row, QueryStatus status,
                                   QueryResponse.Result result,
                                   List<QueryResponse.Clarification> clarifications,
                                   String code, String message, Instant updatedAt) {
        return new QueryResponse(row.id(), status, row.kind(), row.ledger(), row.period(),
                row.assetCode(), row.releaseId(), row.templateKey(), row.templateVersion(),
                result, clarifications, code, message,
                QueryResponse.EvidenceStatus.localReference(), repository.evidence(row),
                row.createdAt(), updatedAt);
    }

    private void authorizeLedger(Actor actor, String ledger, UUID queryId) {
        if (!ledger.isBlank() && !actor.ledgers().contains(ledger)) {
            repository.audit(queryId, actor.subject(), "LEDGER_ACCESS_DENIED",
                    "REJECTED", "FORBIDDEN_LEDGER");
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN_LEDGER",
                    "当前身份无权访问指定账簿。");
        }
    }

    private static void requireActor(Actor actor) {
        if (actor == null || actor.subject() == null || actor.subject().isBlank()
                || actor.ledgers() == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED",
                    "需要有效身份。");
        }
    }

    private static QueryRequest normalize(QueryRequest input) {
        QueryRequest request = input == null
                ? new QueryRequest(null, null, null, null, null) : input;
        String question = bounded(request.question(), 500);
        String ledger = bounded(request.ledger(), 128);
        String period = bounded(request.period(), 64);
        String assetCode = bounded(request.assetCode(), 128);
        return new QueryRequest(question, ledger, period, assetCode,
                request.kind() == null ? QueryKind.READ_ONLY : request.kind());
    }

    private static List<QueryResponse.Clarification> clarifications(QueryRequest request) {
        List<QueryResponse.Clarification> result = new ArrayList<>();
        if (!"资产原值".equals(request.question())) {
            result.add(new QueryResponse.Clarification("question",
                    "当前仅支持固定问题“资产原值”，请确认后提交。"));
        }
        if (request.ledger().isBlank()) {
            result.add(new QueryResponse.Clarification("ledger", "请明确账簿。"));
        } else if (!request.ledger().matches("[A-Za-z0-9_-]{1,16}")) {
            result.add(new QueryResponse.Clarification("ledger", "账簿须为 1–16 位字母、数字、下划线或连字符。"));
        }
        if (request.period().isBlank()) {
            result.add(new QueryResponse.Clarification("period", "请明确会计期间。"));
        } else if (!validPeriod(request.period())) {
            result.add(new QueryResponse.Clarification("period", "会计期间须为有效的 YYYY-MM。"));
        }
        if (request.assetCode().isBlank()) {
            result.add(new QueryResponse.Clarification("assetCode", "请明确资产编码。"));
        } else if (!request.assetCode().matches("[A-Za-z0-9_-]{1,32}")) {
            result.add(new QueryResponse.Clarification("assetCode", "资产编码须为 1–32 位字母、数字、下划线或连字符。"));
        }
        return List.copyOf(result);
    }

    private static boolean validPeriod(String period) {
        if (!period.matches("[0-9]{4}-[0-9]{2}")) {
            return false;
        }
        try {
            YearMonth.parse(period);
            return true;
        } catch (DateTimeParseException invalidPeriod) {
            return false;
        }
    }

    private static String hash(QueryRequest request) {
        StringBuilder canonical = new StringBuilder();
        for (String value : List.of(request.question(), request.ledger(), request.period(),
                request.assetCode(), request.kind().name())) {
            canonical.append(value.length()).append(':').append(value);
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 unavailable", failure);
        }
    }

    private static String bounded(String input, int maximum) {
        String value = text(input);
        if (value.length() > maximum) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INPUT_TOO_LONG",
                    "查询字段超过允许长度。");
        }
        return value;
    }

    private static String text(String value) {
        return value == null ? "" : value.strip();
    }
}
