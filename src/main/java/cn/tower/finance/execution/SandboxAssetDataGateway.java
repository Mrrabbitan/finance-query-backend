package cn.tower.finance.execution;

import cn.tower.finance.api.ApiException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.Properties;
import java.util.regex.Pattern;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.stereotype.Component;

/**
 * A fixed, parameterized read against an object-granted mock view.
 * This private DataSource is deliberately not a Spring bean: it must not disable
 * auto-configuration of the primary finance_control DataSource.
 */
@Component
public final class SandboxAssetDataGateway implements AssetDataGateway {

    private static final String SQL = """
            SELECT asset_code, original_value, value_source
              FROM sandbox.asset_original_value
             WHERE ledger = ? AND period = ? AND asset_code = ?
             LIMIT 2
            """;
    private static final Pattern LEDGER = Pattern.compile("[A-Za-z0-9_-]{1,16}");
    private static final Pattern ASSET_CODE = Pattern.compile("[A-Za-z0-9_-]{1,32}");

    private final DriverManagerDataSource sandboxDataSource;
    private final int queryTimeoutSeconds;

    public SandboxAssetDataGateway(Environment environment) {
        this.queryTimeoutSeconds = positiveProperty(environment,
                "finance.sandbox.query-timeout-seconds", 5, 120);
        int connectTimeoutSeconds = positiveProperty(environment,
                "finance.sandbox.connect-timeout-seconds", 3, 60);
        int socketTimeoutSeconds = positiveProperty(environment,
                "finance.sandbox.socket-timeout-seconds", 8, 180);
        String url = environment.getProperty("finance.sandbox.url", "").strip();
        String user = environment.getProperty("finance.sandbox.user", "").strip();
        String password = environment.getProperty("finance.sandbox.password", "");
        if (url.isBlank() || user.isBlank() || password.isBlank()) {
            this.sandboxDataSource = null;
            return;
        }
        if (!url.startsWith("jdbc:postgresql:")) {
            throw new IllegalArgumentException("finance.sandbox.url must use the local PostgreSQL adapter");
        }
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, user, password);
        Properties properties = new Properties();
        properties.setProperty("connectTimeout", Integer.toString(connectTimeoutSeconds));
        properties.setProperty("socketTimeout", Integer.toString(socketTimeoutSeconds));
        properties.setProperty("ApplicationName", "finance-if02-readonly");
        dataSource.setConnectionProperties(properties);
        this.sandboxDataSource = dataSource;
    }

    @Override
    public Optional<AssetValue> readOriginalValue(String ledger, String period, String assetCode) {
        validateArguments(ledger, period, assetCode);
        if (sandboxDataSource == null) {
            throw error(HttpStatus.SERVICE_UNAVAILABLE, "SANDBOX_NOT_CONFIGURED",
                    "本地只读数据源未配置，未执行取数。");
        }
        try (Connection connection = sandboxDataSource.getConnection()) {
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            try {
                Optional<AssetValue> value;
                try (PreparedStatement statement = connection.prepareStatement(SQL)) {
                    statement.setQueryTimeout(queryTimeoutSeconds);
                    statement.setMaxRows(2);
                    statement.setString(1, ledger);
                    statement.setString(2, period);
                    statement.setString(3, assetCode);
                    try (ResultSet rows = statement.executeQuery()) {
                        if (!rows.next()) {
                            value = Optional.empty();
                        } else {
                            AssetValue asset = new AssetValue(rows.getString("asset_code"),
                                    rows.getBigDecimal("original_value"), rows.getString("value_source"));
                            if (rows.next()) {
                                throw error(HttpStatus.BAD_GATEWAY, "SANDBOX_AMBIGUOUS_RESULT",
                                        "取数契约返回多条同身份记录，已拒绝交付。");
                            }
                            value = Optional.of(asset);
                        }
                    }
                }
                connection.commit();
                return value;
            } catch (SQLException | RuntimeException failure) {
                try {
                    connection.rollback();
                } catch (SQLException ignored) {
                    // Do not expose the JDBC URL, credentials, SQL text or driver error body.
                }
                throw failure;
            }
        } catch (SQLException failure) {
            if (failure instanceof SQLTimeoutException || "57014".equals(failure.getSQLState())) {
                throw error(HttpStatus.GATEWAY_TIMEOUT, "SANDBOX_TIMEOUT", "只读取数超时，未交付结果。");
            }
            if ("42501".equals(failure.getSQLState())) {
                throw error(HttpStatus.SERVICE_UNAVAILABLE, "SANDBOX_ACCESS_NOT_CONFIGURED",
                        "本地只读数据源对象权限未就绪。");
            }
            throw error(HttpStatus.SERVICE_UNAVAILABLE, "SANDBOX_UNAVAILABLE",
                    "本地只读数据源暂不可用，未交付结果。");
        }
    }

    private static void validateArguments(String ledger, String period, String assetCode) {
        if (ledger == null || !LEDGER.matcher(ledger).matches()
                || assetCode == null || !ASSET_CODE.matcher(assetCode).matches()
                || period == null || !period.matches("[0-9]{4}-[0-9]{2}")) {
            throw error(HttpStatus.BAD_REQUEST, "INVALID_EXECUTION_ARGUMENT", "账簿、期间或资产编码格式不符合取数契约。");
        }
        try {
            YearMonth.parse(period);
        } catch (DateTimeParseException invalidPeriod) {
            throw error(HttpStatus.BAD_REQUEST, "INVALID_EXECUTION_ARGUMENT", "会计期间必须为有效的YYYY-MM。");
        }
    }

    private static int positiveProperty(Environment environment, String name, int fallback, int maximum) {
        int value = environment.getProperty(name, Integer.class, fallback);
        if (value < 1 || value > maximum) {
            throw new IllegalArgumentException(name + " is outside the allowed timeout range");
        }
        return value;
    }

    private static ApiException error(HttpStatus status, String code, String message) {
        return new ApiException(status, code, message);
    }
}
