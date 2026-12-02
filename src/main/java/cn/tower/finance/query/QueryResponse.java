package cn.tower.finance.query;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public record QueryResponse(
        UUID id,
        QueryStatus status,
        QueryKind kind,
        String ledger,
        String period,
        String assetCode,
        String releaseId,
        String templateKey,
        String templateVersion,
        Result result,
        List<Clarification> clarifications,
        String code,
        String message,
        EvidenceStatus evidenceStatus,
        JsonNode evidence,
        Instant createdAt,
        Instant updatedAt) {

    public QueryResponse {
        clarifications = List.copyOf(clarifications);
    }

    public record Result(String assetCode, BigDecimal originalValue, String source) {}
    public record Clarification(String field, String message) {}
    public record EvidenceStatus(
            String environment,
            String businessData,
            boolean customerReconciled) {
        public static EvidenceStatus localReference() {
            return new EvidenceStatus("LOCAL_REFERENCE", "SYNTHETIC", false);
        }
    }
}
