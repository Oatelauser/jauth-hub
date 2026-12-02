package io.github.oatelauser.jauthhub;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
final class MfaController {

    private static final String TOTP_METHOD = "totp";
    private static final String RECOVERY_METHOD = "recovery";
    private static final String FORM = MediaType.APPLICATION_FORM_URLENCODED_VALUE;
    private final MfaBrowserFlow flow;
    private final MfaCredentials credentials;
    private final UpstreamAccounts accounts;
    private final FreshAuthentication fresh;

    MfaController(
            MfaBrowserFlow flow, MfaCredentials credentials, UpstreamAccounts accounts, FreshAuthentication fresh) {
        this.flow = flow;
        this.credentials = credentials;
        this.accounts = accounts;
        this.fresh = fresh;
    }

    @GetMapping("/api/session/mfa")
    ResponseEntity<InteractionView> status(HttpServletRequest request) {
        return flow.current(request)
                .map(current -> noStore(new InteractionView(current.stage().wire(), current.id())))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping("/api/account/mfa")
    ResponseEntity<SettingsView> settings(Authentication authentication) {
        String id = authentication.getName();
        return noStore(new SettingsView(credentials.enrolled(id), accounts.canConfirmWithPassword(id)));
    }

    @PostMapping(path = "/api/account/mfa/start", consumes = FORM)
    ResponseEntity<Void> start(
            @RequestParam(required = false) String password,
            Authentication authentication,
            HttpServletRequest request) {
        if (request.getQueryString() != null) {
            return ResponseEntity.badRequest().build();
        }
        String id = authentication.getName();
        if (!fresh.isFresh(authentication)) {
            return redirect("/account/connections?mfa=reauth");
        }
        if (accounts.canConfirmWithPassword(id) && !accounts.passwordMatches(id, password)) {
            return redirect("/account/connections?mfa=password");
        }
        if (!flow.startSettings(request, authentication)) {
            return redirect("/account/connections?mfa=enrolled");
        }
        return redirect("/auth/mfa/setup");
    }

    @PostMapping(path = "/api/session/mfa/setup", consumes = FORM)
    ResponseEntity<MfaBrowserFlow.SetupView> setup(@RequestParam String interactionId, HttpServletRequest request) {
        return noStore(flow.prepareEnrollment(request, enrollment(request, interactionId)));
    }

    @PostMapping(path = "/api/session/mfa/enroll", consumes = FORM)
    ResponseEntity<?> enroll(
            @RequestParam String interactionId,
            @RequestParam String setupId,
            @RequestParam String code,
            HttpServletRequest request) {
        var issued = flow.enroll(request, enrollment(request, interactionId), setupId, code);
        return issued.isEmpty() ? error(HttpStatus.BAD_REQUEST, "bad_code") : noStore(new RecoveryView(issued));
    }

    @PostMapping(path = "/api/session/mfa/verify", consumes = FORM)
    void verify(
            @RequestParam String interactionId,
            @RequestParam String method,
            @RequestParam String code,
            HttpServletRequest request,
            HttpServletResponse response) {
        if (!TOTP_METHOD.equals(method) && !RECOVERY_METHOD.equals(method)) {
            MfaBrowserFlow.redirect(response, MfaBrowserFlow.Page.BAD_CODE);
            return;
        }
        boolean recovery = RECOVERY_METHOD.equals(method);
        try {
            flow.verify(request, response, interactionId, code, recovery);
        } catch (MfaCredentials.RateLimitedException ex) {
            MfaBrowserFlow.redirect(
                    response, recovery ? MfaBrowserFlow.Page.RECOVERY_RATE_LIMITED : MfaBrowserFlow.Page.RATE_LIMITED);
        } catch (MfaUnavailableException ex) {
            MfaBrowserFlow.redirect(response, MfaBrowserFlow.Page.UNAVAILABLE);
        }
    }

    @PostMapping(path = "/api/session/mfa/complete", consumes = FORM)
    void complete(@RequestParam String interactionId, HttpServletRequest request, HttpServletResponse response) {
        flow.acknowledge(request, response, interactionId);
    }

    @PostMapping(path = "/api/session/mfa/cancel", consumes = FORM)
    void cancel(@RequestParam String interactionId, HttpServletRequest request, HttpServletResponse response) {
        flow.cancel(request, response, interactionId);
    }

    @ExceptionHandler(MfaBrowserFlow.ExpiredException.class)
    ResponseEntity<ErrorView> onExpired() {
        return error(HttpStatus.CONFLICT, "expired");
    }

    @ExceptionHandler(MfaCredentials.RateLimitedException.class)
    ResponseEntity<ErrorView> onRateLimit() {
        return error(HttpStatus.TOO_MANY_REQUESTS, "rate_limited");
    }

    @ExceptionHandler(MfaUnavailableException.class)
    ResponseEntity<ErrorView> onUnavailable() {
        return error(HttpStatus.SERVICE_UNAVAILABLE, "unavailable");
    }

    private MfaBrowserFlow.Interaction enrollment(HttpServletRequest request, String id) {
        return flow.current(request, id)
                .filter(current -> current.stage().acceptsEnrollment())
                .orElseThrow(MfaBrowserFlow.ExpiredException::new);
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    private static ResponseEntity<ErrorView> error(HttpStatus status, String code) {
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(new ErrorView(code));
    }

    private static ResponseEntity<Void> redirect(String path) {
        return ResponseEntity.status(HttpStatus.SEE_OTHER)
                .cacheControl(CacheControl.noStore())
                .location(URI.create(path))
                .build();
    }

    record InteractionView(String stage, String interactionId) {}

    record SettingsView(boolean enrolled, boolean canConfirmWithPassword) {}

    record RecoveryView(List<String> recoveryCodes) {}

    record ErrorView(String code) {}
}
