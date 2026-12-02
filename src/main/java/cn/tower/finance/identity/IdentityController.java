package cn.tower.finance.identity;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class IdentityController {
    @GetMapping("/api/v1/me")
    Actor identity(@AuthenticationPrincipal Actor actor) {
        return actor;
    }
}
