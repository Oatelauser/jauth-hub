package io.github.oatelauser.jauthhub;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
final class UpstreamAccountController {

    private final UpstreamCatalog catalog;
    private final UpstreamAccounts accounts;
    private final UpstreamBrowserFlow flow;

    UpstreamAccountController(UpstreamCatalog catalog, UpstreamAccounts accounts, UpstreamBrowserFlow flow) {
        this.catalog = catalog;
        this.accounts = accounts;
        this.flow = flow;
    }

    @GetMapping("/api/session/providers")
    ResponseEntity<List<UpstreamCatalog.Provider>> providers() {
        return sensitive(catalog.enabledProviders());
    }

    @GetMapping("/api/account/upstream")
    ResponseEntity<Connections> connections(Authentication authentication) {
        String account = authentication.getName();
        var bound = accounts.boundProviders(account);
        var providers = catalog.knownProviders().stream()
                .map(provider -> new Connection(
                        provider.id(), provider.name(), bound.contains(provider.id()), catalog.enabled(provider.id())))
                .filter(provider -> provider.enabled() || provider.bound())
                .toList();
        return sensitive(new Connections(providers, accounts.canConfirmWithPassword(account)));
    }

    @PostMapping(path = "/api/account/upstream/{provider}/bind", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    ResponseEntity<Void> bind(
            @PathVariable String provider,
            @RequestParam String password,
            Authentication authentication,
            HttpServletRequest request) {
        if (request.getQueryString() != null) {
            return ResponseEntity.badRequest().build();
        }
        if (!catalog.enabled(provider)) {
            return redirect("/account/connections?error=unavailable");
        }
        String account = authentication.getName();
        if (!accounts.passwordMatches(account, password)) {
            return redirect("/account/connections?error=password");
        }
        if (accounts.boundProviders(account).contains(provider)) {
            return redirect("/account/connections?error=conflict");
        }
        flow.authorizeBinding(request, provider, account);
        return redirect(UpstreamProviderConfiguration.START_PATH + "/" + provider);
    }

    @GetMapping("/api/session/external-signup")
    ResponseEntity<Signup> signup(HttpServletRequest request) {
        var pending = flow.pendingSignup(request);
        if (pending == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        var identity = pending.identity();
        var eligibility = switch (accounts.signupStatus(identity)) {
            case ALLOWED -> "ready";
            case CLOSED -> "closed";
            case VERIFIED_EMAIL_REQUIRED -> "verified_email_required";
        };
        var masked = accounts.trustedVerifiedEmail(identity)
                .map(UpstreamAccountController::mask)
                .orElse(null);
        return sensitive(
                new Signup(pending.confirmationId(), catalog.label(identity.providerId()), eligibility, masked));
    }

    @PostMapping("/api/session/external-signup")
    void create(
            @RequestParam String confirmationId,
            @RequestParam String username,
            HttpServletRequest request,
            HttpServletResponse response) {
        var pending = confirmedSignup(request, confirmationId);
        if (pending == null) {
            redirectSignup(response, SignupError.EXPIRED);
            return;
        }
        try {
            String accountId = accounts.create(pending.identity(), username, pending.version());
            flow.completeLocalLogin(request, response, accountId, pending.remember());
        } catch (UpstreamAccounts.AccountException failure) {
            switch (failure.reason()) {
                case INVALID_USERNAME -> redirectSignup(response, SignupError.USERNAME);
                case CONFLICT -> redirectSignup(response, SignupError.CONFLICT);
                case PROVIDER_CHANGED -> redirectSignup(response, SignupError.EXPIRED);
                default -> redirectSignup(response, SignupError.UNAVAILABLE);
            }
        }
    }

    @PostMapping("/api/session/external-signup/cancel")
    ResponseEntity<Void> cancel(@RequestParam String confirmationId, HttpServletRequest request) {
        if (confirmedSignup(request, confirmationId) == null) {
            return redirect("/register/external?error=expired");
        }
        flow.cancelSignup(request);
        return redirect("/login");
    }

    private UpstreamBrowserFlow.PendingSignup confirmedSignup(HttpServletRequest request, String confirmationId) {
        var pending = flow.pendingSignup(request);
        return pending != null && pending.confirmationId().equals(confirmationId) ? pending : null;
    }

    private static String mask(String email) {
        return email.substring(0, 1) + "***" + email.substring(email.lastIndexOf('@'));
    }

    private static <T> ResponseEntity<T> sensitive(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }

    private static ResponseEntity<Void> redirect(String path) {
        return ResponseEntity.status(HttpStatus.SEE_OTHER)
                .cacheControl(CacheControl.noStore())
                .location(URI.create(path))
                .build();
    }

    private static void redirectSignup(HttpServletResponse response, SignupError error) {
        response.setStatus(HttpServletResponse.SC_SEE_OTHER);
        switch (error) {
            case EXPIRED -> response.setHeader(HttpHeaders.LOCATION, "/register/external?error=expired");
            case USERNAME -> response.setHeader(HttpHeaders.LOCATION, "/register/external?error=username");
            case CONFLICT -> response.setHeader(HttpHeaders.LOCATION, "/register/external?error=conflict");
            case UNAVAILABLE -> response.setHeader(HttpHeaders.LOCATION, "/register/external?error=unavailable");
            default -> throw new IllegalStateException("Unknown signup error");
        }
    }

    private enum SignupError {
        /** The user must read the current confirmation before submitting again. */
        EXPIRED,
        /** The same provider proof can be submitted with a valid username. */
        USERNAME,
        /** The user can choose another username or sign in to the existing account. */
        CONFLICT,
        /** Account creation was disabled or the deployment policy rejected it. */
        UNAVAILABLE
    }

    record Connection(String id, String name, boolean bound, boolean enabled) {}

    record Connections(List<Connection> providers, boolean canConfirmWithPassword) {}

    record Signup(String confirmationId, String providerName, String eligibility, String maskedEmail) {}
}
