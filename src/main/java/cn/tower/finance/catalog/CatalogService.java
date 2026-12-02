package cn.tower.finance.catalog;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import cn.tower.finance.api.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads immutable, locally published catalog snapshots; never executes source SQL. */
@Service
@Transactional(readOnly = true)
public class CatalogService {
    private static final String ASSET_TEMPLATE = "asset-card-original-value";
    private final JdbcTemplate jdbc;

    public CatalogService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Query runs pin this returned release before planning/execution. */
    public PublishedTemplate activeAssetTemplate() {
        return template(activeReleaseId(), ASSET_TEMPLATE);
    }

    public PublishedRelease activeRelease() {
        return release(activeReleaseId());
    }

    public List<ReleaseSummary> publishedReleases() {
        return List.copyOf(jdbc.query("""
                select release_id, release_version, mode, origin, status,
                       published_at, manifest_sha256, summary
                  from finance_catalog_release
                 where status = 'PUBLISHED'
                 order by published_at desc, release_id
                """, CatalogService::mapRelease));
    }

    public PublishedRelease release(String releaseId) {
        identifier(releaseId);
        ReleaseSummary header = releaseSummary(releaseId);
        List<TemplateRow> rows = jdbc.query("""
                select template_key, template_version
                  from finance_catalog_template
                 where release_id = ?
                 order by template_key
                """, (rs, row) -> new TemplateRow(rs.getString("template_key"),
                        rs.getString("template_version")), releaseId);
        List<PublishedTemplate> templates = rows.stream()
                .map(t -> new PublishedTemplate(releaseId, t.key(), t.version(),
                        templateEvidence(releaseId, t.key())))
                .toList();
        return new PublishedRelease(header.releaseId(), header.releaseVersion(), header.mode(),
                header.origin(), header.status(), header.publishedAt(), header.manifestSha256(),
                header.summary(), templates);
    }

    public PublishedTemplate template(String releaseId, String templateKey) {
        identifier(releaseId);
        identifier(templateKey);
        List<String> versions = jdbc.query("""
                select t.template_version
                  from finance_catalog_template t
                  join finance_catalog_release r on r.release_id = t.release_id
                 where t.release_id = ? and t.template_key = ? and r.status = 'PUBLISHED'
                """, (rs, row) -> rs.getString(1), releaseId, templateKey);
        if (versions.isEmpty()) {
            throw missing("未找到该已发布模板版本。");
        }
        return new PublishedTemplate(releaseId, templateKey, versions.getFirst(),
                templateEvidence(releaseId, templateKey));
    }

    /** Returns only redacted evidence explicitly included in a published snapshot. */
    public List<Evidence> publishedEvidence(String releaseId) {
        identifier(releaseId);
        releaseSummary(releaseId);
        return List.copyOf(jdbc.query("""
                select e.evidence_id, e.origin, e.verification_status, e.scope,
                       e.locator, e.source_sha256, e.summary, e.limitations
                  from finance_catalog_evidence e
                  join finance_catalog_release r on r.release_id = e.release_id
                 where e.release_id = ? and r.status = 'PUBLISHED'
                   and e.visibility = 'PUBLISHED_REDACTED' and e.redacted
                   and e.verification_status <> 'PENDING'
                 order by e.evidence_order, e.evidence_id
                """, CatalogService::mapEvidence, releaseId));
    }

    public Evidence publishedEvidence(String releaseId, String evidenceId) {
        identifier(evidenceId);
        return publishedEvidence(releaseId).stream().filter(e -> e.id().equals(evidenceId))
                .findFirst().orElseThrow(() -> missing("未找到可公开读取的已发布证据。"));
    }

    /** Caller must enforce governance authorization; draft evidence stays out of catalog APIs. */
    public List<Evidence> pendingEvidence() {
        return List.copyOf(jdbc.query("""
                select e.evidence_id, e.origin, e.verification_status, e.scope,
                       e.locator, e.source_sha256, e.summary, e.limitations
                  from finance_catalog_evidence e
                  join finance_catalog_release r on r.release_id = e.release_id
                 where r.status = 'DRAFT' and e.verification_status = 'PENDING'
                   and e.visibility = 'GOVERNANCE_ONLY' and e.redacted
                 order by e.evidence_id
                """, CatalogService::mapEvidence));
    }

    private String activeReleaseId() {
        List<String> active = jdbc.query("""
                select r.release_id
                  from finance_catalog_active a
                  join finance_catalog_release r on r.release_id = a.release_id
                 where a.singleton and r.status = 'PUBLISHED'
                """, (rs, row) -> rs.getString(1));
        if (active.size() != 1) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "CATALOG_RELEASE_UNAVAILABLE",
                    "当前没有可执行的本地已发布版本。");
        }
        return active.getFirst();
    }

    private ReleaseSummary releaseSummary(String releaseId) {
        List<ReleaseSummary> releases = jdbc.query("""
                select release_id, release_version, mode, origin, status,
                       published_at, manifest_sha256, summary
                  from finance_catalog_release
                 where release_id = ? and status = 'PUBLISHED'
                """, CatalogService::mapRelease, releaseId);
        if (releases.isEmpty()) {
            throw missing("未找到该已发布版本。");
        }
        return releases.getFirst();
    }

    private List<Evidence> templateEvidence(String releaseId, String templateKey) {
        return List.copyOf(jdbc.query("""
                select evidence_id, origin, verification_status, scope, locator,
                       source_sha256, summary, limitations
                  from finance_catalog_evidence
                 where release_id = ? and template_key = ?
                   and visibility = 'PUBLISHED_REDACTED' and redacted
                   and verification_status <> 'PENDING'
                 order by evidence_order, evidence_id
                """, CatalogService::mapEvidence, releaseId, templateKey));
    }

    private static ReleaseSummary mapRelease(ResultSet rs, int row) throws SQLException {
        return new ReleaseSummary(rs.getString("release_id"), rs.getString("release_version"),
                rs.getString("mode"), rs.getString("origin"), rs.getString("status"),
                rs.getTimestamp("published_at").toInstant(), rs.getString("manifest_sha256"),
                rs.getString("summary"));
    }

    private static Evidence mapEvidence(ResultSet rs, int row) throws SQLException {
        var sqlArray = rs.getArray("limitations");
        List<String> limitations;
        try {
            limitations = Arrays.asList((String[]) sqlArray.getArray());
        } finally {
            sqlArray.free();
        }
        return new Evidence(rs.getString("evidence_id"), rs.getString("origin"),
                rs.getString("verification_status"), rs.getString("scope"), rs.getString("locator"),
                rs.getString("source_sha256"), rs.getString("summary"), limitations);
    }

    private static void identifier(String value) {
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,95}")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CATALOG_IDENTIFIER", "目录标识格式不正确。");
        }
    }

    private static ApiException missing(String message) {
        return new ApiException(HttpStatus.NOT_FOUND, "CATALOG_NOT_FOUND", message);
    }

    private record TemplateRow(String key, String version) { }

    public record PublishedTemplate(String releaseId, String templateKey, String templateVersion,
                                    List<Evidence> evidence) {
        public PublishedTemplate {
            Objects.requireNonNull(releaseId);
            Objects.requireNonNull(templateKey);
            Objects.requireNonNull(templateVersion);
            evidence = List.copyOf(evidence);
        }
    }

    public record Evidence(String id, String origin, String verificationStatus, String scope,
                           String locator, String sourceSha256, String summary,
                           List<String> limitations) {
        public Evidence {
            limitations = List.copyOf(limitations);
        }
    }

    public record ReleaseSummary(String releaseId, String releaseVersion, String mode, String origin,
                                 String status, Instant publishedAt, String manifestSha256,
                                 String summary) { }

    public record PublishedRelease(String releaseId, String releaseVersion, String mode, String origin,
                                   String status, Instant publishedAt, String manifestSha256,
                                   String summary, List<PublishedTemplate> templates) {
        public PublishedRelease {
            templates = List.copyOf(templates);
        }
    }
}
