package io.github.oatelauser.jauthhub;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
final class AccountRecoveryController {

    private static final String RECOVERY = "/api/session/password-recovery";
    private final AccountRecovery recovery;
    private final AccountRecoveryMail mail;
    private final UpstreamAccounts accounts;
    private final FreshAuthentication fresh;

    AccountRecoveryController(
            AccountRecovery recovery, AccountRecoveryMail mail, UpstreamAccounts accounts, FreshAuthentication fresh) {
        this.recovery = recovery;
        this.mail = mail;
        this.accounts = accounts;
        this.fresh = fresh;
    }

    @GetMapping(RECOVERY)
    ResponseEntity<RecoveryMode> mode() {
        return reply(HttpStatus.OK, new RecoveryMode(mail.isEmailMode() ? "email" : "intranet", mail.available()));
    }

    @PostMapping(path = RECOVERY, consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    ResponseEntity<?> request(@RequestParam String email, HttpServletRequest request) {
        if (request.getQueryString() != null) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request");
        }
        if (!mail.isEmailMode()) {
            return error(HttpStatus.CONFLICT, "intranet_recovery");
        }
        if (!mail.available()) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "unavailable");
        }
        mail.request(email);
        return reply(HttpStatus.ACCEPTED, new StatusView("accepted"));
    }

    @PostMapping(path = RECOVERY + "/complete", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    ResponseEntity<?> complete(
            @RequestParam String token, @RequestParam String newPassword, HttpServletRequest request) {
        if (request.getQueryString() != null) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request");
        }
        return outcome(recovery.consume(token, newPassword));
    }

    @GetMapping("/api/account/security")
    ResponseEntity<SecurityView> security(Authentication authentication) {
        String subject = authentication.getName();
        return reply(
                HttpStatus.OK,
                new SecurityView(accounts.hasLocalPassword(subject), accounts.hostManagedPassword(subject)));
    }

    @PostMapping(path = "/api/account/password", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    ResponseEntity<?> change(
            @RequestParam String currentPassword,
            @RequestParam String newPassword,
            Authentication authentication,
            HttpServletRequest request) {
        if (request.getQueryString() != null) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request");
        }
        fresh.require(authentication);
        var result = recovery.changePassword(authentication, currentPassword, newPassword);
        if (result == AccountRecovery.Outcome.CHANGED) {
            endSession(request);
        }
        return outcome(result);
    }

    static void endSession(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        SecurityContextHolder.clearContext();
    }

    private static ResponseEntity<?> outcome(AccountRecovery.Outcome outcome) {
        return switch (outcome) {
            case CHANGED -> reply(HttpStatus.OK, new StatusView("changed"));
            case INVALID_PASSWORD -> error(HttpStatus.BAD_REQUEST, "invalid_password");
            case INVALID_CURRENT_PASSWORD -> error(HttpStatus.BAD_REQUEST, "invalid_current_password");
            case MANAGED_BY_HOST -> error(HttpStatus.CONFLICT, "password_managed_by_host");
            case INVALID_CHALLENGE -> error(HttpStatus.BAD_REQUEST, "invalid_challenge");
            case STALE_SESSION -> error(HttpStatus.UNAUTHORIZED, "login_required");
        };
    }

    @ExceptionHandler(FreshAuthentication.RequiredException.class)
    ResponseEntity<ErrorView> onReauthentication() {
        return error(HttpStatus.FORBIDDEN, "reauth_required");
    }

    private static ResponseEntity<ErrorView> error(HttpStatus status, String code) {
        return reply(status, new ErrorView(code));
    }

    private static <T> ResponseEntity<T> reply(HttpStatus status, T body) {
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(body);
    }

    record RecoveryMode(String mode, boolean available) {}

    record SecurityView(boolean hasPassword, boolean hostManagedPassword) {}

    record StatusView(String status) {}

    record ErrorView(String code) {}
}
