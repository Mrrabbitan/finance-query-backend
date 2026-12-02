package cn.tower.finance.catalog;

import java.util.List;

import cn.tower.finance.api.ApiException;
import cn.tower.finance.identity.Actor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Published catalog is authenticated; draft evidence additionally needs governance role. */
@RestController
@RequestMapping("/api/v1")
public class CatalogController {
    private final CatalogService catalog;

    public CatalogController(CatalogService catalog) {
        this.catalog = catalog;
    }

    @GetMapping("/catalog/releases/active")
    public ResponseEntity<CatalogService.PublishedRelease> active(@AuthenticationPrincipal Actor actor) {
        authenticated(actor);
        return response(catalog.activeRelease());
    }

    @GetMapping("/catalog/releases")
    public ResponseEntity<List<CatalogService.ReleaseSummary>> releases(@AuthenticationPrincipal Actor actor) {
        authenticated(actor);
        return response(catalog.publishedReleases());
    }

    @GetMapping("/catalog/releases/{releaseId}")
    public ResponseEntity<CatalogService.PublishedRelease> release(@AuthenticationPrincipal Actor actor,
                                                                 @PathVariable String releaseId) {
        authenticated(actor);
        return response(catalog.release(releaseId));
    }

    @GetMapping("/catalog/releases/{releaseId}/templates/{templateKey}")
    public ResponseEntity<CatalogService.PublishedTemplate> template(@AuthenticationPrincipal Actor actor,
            @PathVariable String releaseId, @PathVariable String templateKey) {
        authenticated(actor);
        return response(catalog.template(releaseId, templateKey));
    }

    @GetMapping("/catalog/releases/{releaseId}/evidence")
    public ResponseEntity<List<CatalogService.Evidence>> evidence(@AuthenticationPrincipal Actor actor,
                                                                @PathVariable String releaseId) {
        authenticated(actor);
        return response(catalog.publishedEvidence(releaseId));
    }

    @GetMapping("/catalog/releases/{releaseId}/evidence/{evidenceId}")
    public ResponseEntity<CatalogService.Evidence> evidence(@AuthenticationPrincipal Actor actor,
            @PathVariable String releaseId, @PathVariable String evidenceId) {
        authenticated(actor);
        return response(catalog.publishedEvidence(releaseId, evidenceId));
    }

    @GetMapping("/governance/catalog/evidence/pending")
    public ResponseEntity<List<CatalogService.Evidence>> pending(@AuthenticationPrincipal Actor actor) {
        authenticated(actor);
        if (!actor.governance()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "GOVERNANCE_REQUIRED", "该目录需要治理审核权限。");
        }
        return response(catalog.pendingEvidence());
    }

    private static void authenticated(Actor actor) {
        if (actor == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", "请先认证。");
        }
    }

    private static <T> ResponseEntity<T> response(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
