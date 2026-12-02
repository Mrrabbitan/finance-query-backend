package cn.tower.finance.query;

import cn.tower.finance.identity.Actor;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/queries")
public class QueryController {
    private final QueryService queries;

    public QueryController(QueryService queries) {
        this.queries = queries;
    }

    @PostMapping
    public ResponseEntity<QueryResponse> submit(
            @AuthenticationPrincipal Actor actor,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) QueryRequest request) {
        QueryService.Submission result = queries.submit(actor, key, request);
        return ResponseEntity.status(result.httpStatus())
                .location(URI.create("/api/v1/queries/" + result.response().id()))
                .header("Idempotency-Replayed", Boolean.toString(result.replayed()))
                .body(result.response());
    }

    @GetMapping("/{id}")
    public QueryResponse get(@AuthenticationPrincipal Actor actor, @PathVariable UUID id) {
        return queries.get(actor, id);
    }
}
