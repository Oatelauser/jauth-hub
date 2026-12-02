package io.github.oatelauser.jauthhub;

import io.github.oatelauser.springplus.security.annotation.RequiresRole;
import io.github.oatelauser.springplus.web.response.SimpleResponse;
import java.util.Locale;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
class AdminAccountLifecycleController {

    private final AccountLifecycle lifecycle;
    private final FreshAuthentication fresh;

    AdminAccountLifecycleController(AccountLifecycle lifecycle, FreshAuthentication fresh) {
        this.lifecycle = lifecycle;
        this.fresh = fresh;
    }

    @GetMapping
    public ResponseEntity<?> accounts(
            Authentication administrator,
            @RequestParam(defaultValue = "") String q,
            @RequestParam(required = false) AccountLifecycle.DeletionState deletionState) {
        return reply(lifecycle.lookup(administrator, q, deletionState));
    }

    @GetMapping("/{id}")
    public ResponseEntity<?> detail(Authentication administrator, @PathVariable String id) {
        var detail = lifecycle.detail(administrator, id);
        return detail.isPresent() ? reply(detail.get()) : error(HttpStatus.NOT_FOUND, "not_found");
    }

    @PostMapping("/{id}/{operation:enable|disable}")
    public ResponseEntity<?> availability(
            Authentication administrator,
            @PathVariable String id,
            @PathVariable String operation,
            @RequestBody AccountDeletionController.Confirmation input) {
        requireConfirmed(administrator, input.confirmed());
        return outcome(lifecycle.setEnabled(administrator, id, "enable".equals(operation)));
    }

    @PostMapping("/{id}/deletion/begin")
    public ResponseEntity<?> begin(
            Authentication administrator,
            @PathVariable String id,
            @RequestBody AccountDeletionController.Confirmation input) {
        requireConfirmed(administrator, input.confirmed());
        return outcome(lifecycle.beginDeletion(administrator, id));
    }

    @PostMapping("/{id}/deletion/complete")
    public ResponseEntity<?> complete(
            Authentication administrator,
            @PathVariable String id,
            @RequestBody AccountDeletionController.Confirmation input) {
        requireConfirmed(administrator, input.confirmed());
        return outcome(lifecycle.completeDeletion(administrator, id));
    }

    @PostMapping("/{id}/apps/{application}/transfer")
    public ResponseEntity<?> transfer(
            Authentication administrator,
            @PathVariable String id,
            @PathVariable String application,
            @RequestBody Transfer input) {
        requireConfirmed(administrator, input.confirmed());
        return outcome(lifecycle.transferApplication(administrator, id, application, input.recipientId()));
    }

    @PostMapping("/{id}/apps/{application}/dispose")
    public ResponseEntity<?> dispose(
            Authentication administrator,
            @PathVariable String id,
            @PathVariable String application,
            @RequestBody AccountDeletionController.Confirmation input) {
        requireConfirmed(administrator, input.confirmed());
        return outcome(lifecycle.disposeApplication(administrator, id, application));
    }

    private void requireConfirmed(Authentication authentication, boolean confirmed) {
        if (!confirmed) {
            throw new ConfirmationRequiredException();
        }
        fresh.require(authentication);
    }

    private static ResponseEntity<?> outcome(AccountLifecycle.Outcome status) {
        return switch (status) {
            case APPLIED, UNCHANGED -> reply(new Change(status));
            case FORBIDDEN -> error(HttpStatus.FORBIDDEN, code(status));
            case NOT_FOUND -> error(HttpStatus.NOT_FOUND, code(status));
            case INVALID_RECIPIENT -> error(HttpStatus.BAD_REQUEST, code(status));
            default -> error(HttpStatus.CONFLICT, code(status));
        };
    }

    @ExceptionHandler(ConfirmationRequiredException.class)
    ResponseEntity<AccountDeletionController.Failure> onUnconfirmed() {
        return error(HttpStatus.BAD_REQUEST, "confirmation_required");
    }

    @ExceptionHandler(FreshAuthentication.RequiredException.class)
    ResponseEntity<AccountDeletionController.Failure> onReauthentication() {
        return error(HttpStatus.FORBIDDEN, "reauth_required");
    }

    private static String code(AccountLifecycle.Outcome status) {
        return status.name().toLowerCase(Locale.ROOT);
    }

    private static ResponseEntity<AccountDeletionController.Failure> error(HttpStatus status, String code) {
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(new AccountDeletionController.Failure(code));
    }

    private static <T> ResponseEntity<SimpleResponse<T>> reply(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SimpleResponse.ok(value));
    }

    record Transfer(boolean confirmed, String recipientId) {}

    record Change(AccountLifecycle.Outcome status) {}

    static final class ConfirmationRequiredException extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
}
