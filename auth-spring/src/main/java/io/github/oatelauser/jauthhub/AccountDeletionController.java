package io.github.oatelauser.jauthhub;

import io.github.oatelauser.springplus.web.response.SimpleResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/account/deletion")
final class AccountDeletionController {

    private final AccountLifecycle lifecycle;
    private final FreshAuthentication fresh;

    AccountDeletionController(AccountLifecycle lifecycle, FreshAuthentication fresh) {
        this.lifecycle = lifecycle;
        this.fresh = fresh;
    }

    @GetMapping
    ResponseEntity<?> status(Authentication authentication) {
        var snapshot = lifecycle.deletionStatus(authentication);
        if (snapshot.isEmpty()) {
            return error(HttpStatus.UNAUTHORIZED, "login_required");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SimpleResponse.ok(snapshot.get()));
    }

    @PostMapping
    ResponseEntity<?> requestDeletion(Authentication authentication, @RequestBody Confirmation input) {
        if (!input.confirmed()) {
            return error(HttpStatus.BAD_REQUEST, "confirmation_required");
        }
        fresh.require(authentication);
        return switch (lifecycle.requestDeletion(authentication)) {
            case APPLIED, UNCHANGED -> status(authentication);
            case FORBIDDEN -> error(HttpStatus.UNAUTHORIZED, "login_required");
            default -> error(HttpStatus.CONFLICT, "deletion_unavailable");
        };
    }

    @ExceptionHandler(FreshAuthentication.RequiredException.class)
    ResponseEntity<Failure> onReauthentication() {
        return error(HttpStatus.FORBIDDEN, "reauth_required");
    }

    private static ResponseEntity<Failure> error(HttpStatus status, String code) {
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(new Failure(code));
    }

    record Confirmation(boolean confirmed) {}

    record Failure(String code) {}
}
