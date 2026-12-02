package cn.tower.finance.execution;

/**
 * IF09 is a separate, explicitly selected tool, not a fallback for an empty IF02 result.
 * A future adapter must implement approved identity, task ownership, idempotency,
 * status lookup and confirmed cancellation contracts before any upstream submission.
 */
public interface OriginalSystemTaskPort {

    AssetDataGateway.AssetValue submitOriginalValueTask(
            String ledger, String period, String assetCode, String idempotencyKey);
}
