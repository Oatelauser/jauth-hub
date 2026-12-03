package io.github.oatelauser.jauthhub;

import io.github.oatelauser.springplus.security.annotation.RequiresRole;
import io.github.oatelauser.springplus.web.response.SimpleResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/signup-policy")
@RequiresRole(role = RequiresRole.ROLE_ADMIN)
class SignupPolicyAdminController {

    private final SignupPolicy policy;
    private final FreshAuthentication fresh;
    private final boolean emailRequired;
    private final boolean developersOpen;

    SignupPolicyAdminController(
            SignupPolicy policy,
            FreshAuthentication fresh,
            @Value("${JAUTH_ACCOUNT_MAIL_POLICY:verified-email}") String mailPolicy,
            @Value("${jauth.developer.open-management:false}") boolean developersOpen) {
        this.policy = policy;
        this.fresh = fresh;
        this.emailRequired = AccountFields.requiresVerifiedEmail(mailPolicy);
        this.developersOpen = developersOpen;
    }

    @GetMapping
    public ResponseEntity<SimpleResponse<View>> read() {
        return reply(policy.status());
    }

    @PutMapping
    public ResponseEntity<SimpleResponse<View>> change(Authentication administrator, @Valid @RequestBody Change input) {
        fresh.require(administrator);
        var kind = SignupPolicy.Kind.valueOf(input.kind().toUpperCase(Locale.ROOT));
        return reply(policy.change(administrator.getName(), kind, input.enabled(), input.expectedVersion()));
    }

    private ResponseEntity<SimpleResponse<View>> reply(SignupPolicy.Status status) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(SimpleResponse.ok(new View(status, emailRequired, developersOpen)));
    }

    record Change(
            @NotNull @Pattern(regexp = "local|external") String kind,
            @NotNull Boolean enabled,
            @NotNull @Min(0) Long expectedVersion) {}

    record View(SignupPolicy.Status signup, boolean emailRequired, boolean developersOpen) {}
}
