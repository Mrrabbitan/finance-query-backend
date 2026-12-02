package cn.tower.finance.execution;

import java.math.BigDecimal;
import java.util.Optional;

/** IF02: the caller must check the trusted actor's ledger scope before invoking this port. */
public interface AssetDataGateway {

    Optional<AssetValue> readOriginalValue(String ledger, String period, String assetCode);

    /** Values in the local adapter are synthetic; source always identifies the mock rule. */
    public record AssetValue(String assetCode, BigDecimal originalValue, String source) {}
}
