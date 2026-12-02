package cn.tower.finance.query;

/** No SQL or caller-supplied identity is accepted by this contract. */
public record QueryRequest(
        String question,
        String ledger,
        String period,
        String assetCode,
        QueryKind kind) {
}
