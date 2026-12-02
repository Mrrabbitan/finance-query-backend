package cn.tower.finance.query;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Repository
public class QueryRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final TransactionTemplate transactions;

    public QueryRepository(JdbcTemplate jdbc, ObjectMapper mapper,
                           PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public record Row(UUID id, String owner, String hash, String ledger, String period,
                      String assetCode, QueryKind kind, QueryStatus status,
                      String releaseId, String templateKey, String templateVersion,
                      String evidenceJson, String responseJson, int httpStatus,
                      Instant createdAt, Instant updatedAt) {}
    public record Claim(boolean created, Row row) {}

    public Claim claim(String owner, String key, String hash, QueryRequest request) {
        return transactions.execute(ignored -> {
            UUID id = UUID.randomUUID();
            Instant now = Instant.now();
            List<UUID> inserted = jdbc.query("""
                    INSERT INTO finance_query_run
                      (id, owner_subject, idempotency_key, request_hash, ledger, period,
                       asset_code, kind, status, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'RUNNING', ?, ?)
                    ON CONFLICT (owner_subject, idempotency_key) DO NOTHING
                    RETURNING id
                    """, (rs, index) -> rs.getObject(1, UUID.class),
                    id, owner, key, hash, request.ledger(), request.period(),
                    request.assetCode(), request.kind().name(),
                    Timestamp.from(now), Timestamp.from(now));
            if (!inserted.isEmpty()) {
                audit(id, owner, "QUERY_CREATED", "RUNNING", "ACCEPTED");
                return new Claim(true, find(id).orElseThrow());
            }
            Row existing = jdbc.query("""
                    SELECT * FROM finance_query_run
                    WHERE owner_subject = ? AND idempotency_key = ?
                    """, this::row, owner, key).stream().findFirst().orElseThrow();
            return new Claim(false, existing);
        });
    }

    public Optional<Row> find(UUID id) {
        return jdbc.query("SELECT * FROM finance_query_run WHERE id = ?",
                this::row, id).stream().findFirst();
    }

    public Row bindTemplate(Row row, String releaseId, String templateKey,
                            String templateVersion, JsonNode evidence) {
        return transactions.execute(ignored -> {
            int changed = jdbc.update("""
                    UPDATE finance_query_run
                    SET release_id = ?, template_key = ?, template_version = ?,
                        evidence_json = ?::jsonb, updated_at = ?
                    WHERE id = ? AND status = 'RUNNING'
                    """, releaseId, templateKey, templateVersion,
                    mapper.writeValueAsString(evidence), Timestamp.from(Instant.now()), row.id());
            if (changed != 1) {
                throw new IllegalStateException("Query is no longer running");
            }
            audit(row.id(), row.owner(), "TEMPLATE_BOUND", "RUNNING", "VERSION_SELECTED");
            return find(row.id()).orElseThrow();
        });
    }

    public void finish(Row row, QueryResponse response, int httpStatus) {
        transactions.executeWithoutResult(ignored -> {
            int changed = jdbc.update("""
                    UPDATE finance_query_run
                    SET status = ?, response_json = ?::jsonb, http_status = ?, updated_at = ?
                    WHERE id = ? AND status = 'RUNNING'
                    """, response.status().name(), mapper.writeValueAsString(response),
                    httpStatus, Timestamp.from(response.updatedAt()), row.id());
            if (changed != 1) {
                throw new IllegalStateException("Query terminal state has already been recorded");
            }
            audit(row.id(), row.owner(), "QUERY_FINISHED",
                    response.status().name(), response.code());
        });
    }

    public QueryResponse response(Row row) {
        return mapper.readValue(row.responseJson(), QueryResponse.class);
    }

    public JsonNode evidence(Row row) {
        return row.evidenceJson() == null ? mapper.createArrayNode()
                : mapper.readTree(row.evidenceJson());
    }

    public void audit(UUID queryId, String subject, String event, String outcome, String code) {
        jdbc.update("""
                INSERT INTO finance_query_audit
                    (id, query_id, actor_subject, event_type, outcome, code, request_id, occurred_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), queryId, subject, event, outcome, code,
                MDC.get("request_id"), Timestamp.from(Instant.now()));
    }

    private Row row(ResultSet rs, int index) throws SQLException {
        return new Row(rs.getObject("id", UUID.class), rs.getString("owner_subject"),
                rs.getString("request_hash"), rs.getString("ledger"), rs.getString("period"),
                rs.getString("asset_code"), QueryKind.valueOf(rs.getString("kind")),
                QueryStatus.valueOf(rs.getString("status")), rs.getString("release_id"),
                rs.getString("template_key"), rs.getString("template_version"),
                rs.getString("evidence_json"), rs.getString("response_json"),
                rs.getInt("http_status"), rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }
}
