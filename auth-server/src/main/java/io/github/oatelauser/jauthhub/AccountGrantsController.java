package io.github.oatelauser.jauthhub;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.util.List;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
final class AccountGrantsController {

    private final AccountGrants grants;
    private final SecurityContextLogoutHandler logout = new SecurityContextLogoutHandler();

    AccountGrantsController(AccountGrants grants) {
        this.grants = grants;
    }

    @GetMapping("/api/account/authorizations")
    ResponseEntity<ApplicationList> applications(Authentication authentication) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new ApplicationList(grants.list(authentication.getName())));
    }

    @PostMapping("/api/account/authorizations/revoke")
    ResponseEntity<Void> revoke(@RequestParam String id, Authentication authentication) {
        try {
            return grants.revokeApplication(authentication, id)
                    ? redirect("/account/apps?revoked")
                    : redirect("/account/apps?error=expired");
        } catch (DataAccessException ex) {
            return redirect("/account/apps?error=unavailable");
        }
    }

    @PostMapping("/api/account/sessions/revoke-all")
    ResponseEntity<Void> revokeAll(
            Authentication authentication, HttpServletRequest request, HttpServletResponse response) {
        try {
            if (!grants.revokeAllSessions(authentication)) {
                return redirect("/account/connections?session=expired");
            }
        } catch (DataAccessException ex) {
            return redirect("/account/connections?session=unavailable");
        }
        logout.logout(request, response, authentication);
        return redirect("/login?all-devices");
    }

    private static ResponseEntity<Void> redirect(String path) {
        return ResponseEntity.status(HttpStatus.SEE_OTHER)
                .cacheControl(CacheControl.noStore())
                .location(URI.create(path))
                .build();
    }

    record ApplicationList(List<AccountGrants.Application> applications) {}
}
