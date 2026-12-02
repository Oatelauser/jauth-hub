package io.github.oatelauser.jauthhub;

import io.github.oatelauser.springplus.security.annotation.RequiresRole;
import io.github.oatelauser.springplus.web.response.SimpleResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/audit")
@RequiresRole(role = RequiresRole.ROLE_ADMIN)
class AdminSecurityAuditController {

    private final SecurityAudit audit;

    AdminSecurityAuditController(SecurityAudit audit) {
        this.audit = audit;
    }

    @GetMapping
    public ResponseEntity<SimpleResponse<SecurityAudit.Page>> events(
            @RequestParam(required = false) String eventType,
            @RequestParam(required = false) String actorAccountId,
            @RequestParam(required = false) String targetAccountId,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer limit) {
        var result = audit.page(eventType, actorAccountId, targetAccountId, cursor, limit);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SimpleResponse.ok(result));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<AccountDeletionController.Failure> invalidFilter() {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .cacheControl(CacheControl.noStore())
                .body(new AccountDeletionController.Failure("invalid_audit_filter"));
    }
}
