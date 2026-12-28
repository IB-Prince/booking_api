package dev.bookingapi.tenant;

import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Test-only endpoint that reports which tenant the API key resolved to. */
@RestController
class WhoAmIController {

    @GetMapping("/api/test/whoami")
    UUID whoAmI(@AuthenticationPrincipal UUID tenantId) {
        return tenantId;
    }
}
