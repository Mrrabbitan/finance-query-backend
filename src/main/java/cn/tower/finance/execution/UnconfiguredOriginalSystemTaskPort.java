package cn.tower.finance.execution;

import cn.tower.finance.api.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Local MVP: no external endpoint, HTTP client, credentials or fabricated task results. */
@Component
public final class UnconfiguredOriginalSystemTaskPort implements OriginalSystemTaskPort {

    @Override
    public AssetDataGateway.AssetValue submitOriginalValueTask(
            String ledger, String period, String assetCode, String idempotencyKey) {
        throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "IF09_NOT_CONFIGURED",
                "原系统任务接口尚未接入；本地MVP未提交任务，也未用模拟结果替代原系统返回。");
    }
}
