package io.github.oatelauser.jauthhub;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.oatelauser.springplus.security.annotation.RequiresRole;
import io.github.oatelauser.springplus.web.response.SimpleResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/accounts")
@RequiresRole(role = RequiresRole.ROLE_ADMIN)
class AdminAccountRecoveryController {

    private final JdbcTemplate jdbc;
    private final AccountRecovery recovery;
    private final AccountRecoveryMail mail;
    private final FreshAuthentication fresh;

    AdminAccountRecoveryController(
            JdbcTemplate jdbc, AccountRecovery recovery, AccountRecoveryMail mail, FreshAuthentication fresh) {
        this.jdbc = jdbc;
        this.recovery = recovery;
        this.mail = mail;
        this.fresh = fresh;
    }

    @GetMapping("/recovery-target")
    public ResponseEntity<?> target(@RequestParam String username) {
        if (!AccountFields.validUsername(username)) {
            return error(HttpStatus.NOT_FOUND, "target_missing");
        }
        var found = jdbc.query(
                """
                select a.id, a.username, a.password_hash is not null as has_password,
                    m.account_id is not null as mfa_enrolled
                from jauth_local_account a
                left join jauth_mfa_credential m on m.account_id = a.id
                where a.username = ? and a.enabled = true
                """,
                (row, index) -> new TargetView(
                        row.getString("id"),
                        row.getString("username"),
                        row.getBoolean("has_password"),
                        row.getBoolean("mfa_enrolled"),
                        !mail.isEmailMode()),
                username);
        return found.isEmpty() ? error(HttpStatus.NOT_FOUND, "target_missing") : reply(found.getFirst());
    }

    @PostMapping("/{id}/password-recovery")
    public ResponseEntity<?> password(
            Authentication administrator, @PathVariable String id, @RequestBody Confirmation input) {
        if (!input.confirmed()) {
            return error(HttpStatus.BAD_REQUEST, "confirmation_required");
        }
        if (mail.isEmailMode()) {
            return error(HttpStatus.CONFLICT, "email_recovery_required");
        }
        fresh.require(administrator);
        var challenge = recovery.issueIntranet(administrator, id);
        return challenge.isEmpty()
                ? error(HttpStatus.CONFLICT, "recovery_unavailable")
                : reply(new ResetTokenView(challenge.get().token()));
    }

    @PostMapping("/{id}/mfa-reset")
    public ResponseEntity<?> mfa(
            Authentication administrator, @PathVariable String id, @RequestBody Confirmation input) {
        if (!input.confirmed()) {
            return error(HttpStatus.BAD_REQUEST, "confirmation_required");
        }
        fresh.require(administrator);
        return recovery.resetMfa(administrator, id)
                ? reply(new AccountRecoveryController.StatusView("reset"))
                : error(HttpStatus.CONFLICT, "recovery_unavailable");
    }

    @ExceptionHandler(FreshAuthentication.RequiredException.class)
    ResponseEntity<?> onReauthentication() {
        return error(HttpStatus.FORBIDDEN, "reauth_required");
    }

    private static ResponseEntity<AccountRecoveryController.ErrorView> error(HttpStatus status, String code) {
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(new AccountRecoveryController.ErrorView(code));
    }

    private static <T> ResponseEntity<SimpleResponse<T>> reply(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SimpleResponse.ok(value));
    }

    record Confirmation(boolean confirmed) {}

    record TargetView(String id, String username, boolean hasPassword, boolean mfaEnrolled, boolean intranetRecovery) {}

    record ResetTokenView(
            @JsonProperty(access = JsonProperty.Access.READ_ONLY)
            String token) {
        @Override
        public String toString() {
            return "ResetTokenView";
        }
    }
}
