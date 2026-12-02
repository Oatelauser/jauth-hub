package io.github.oatelauser.jauthhub;

import jakarta.servlet.http.HttpServletRequest;
import java.security.Principal;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsent;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class BrowserAuthController {

    private final RegisteredClientRepository clients;
    private final OAuth2AuthorizationService authorizations;
    private final OAuth2AuthorizationConsentService consents;
    private final ResourceScopeCatalog catalog;

    BrowserAuthController(
            RegisteredClientRepository clients,
            OAuth2AuthorizationService authorizations,
            OAuth2AuthorizationConsentService consents,
            ResourceScopeCatalog catalog) {
        this.clients = clients;
        this.authorizations = authorizations;
        this.consents = consents;
        this.catalog = catalog;
    }

    @GetMapping("/api/session/csrf")
    ResponseEntity<CsrfResponse> csrf(CsrfToken token, Principal principal) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new CsrfResponse(token.getParameterName(), token.getToken(), principal != null));
    }

    @GetMapping("/api/authorization/consent")
    ResponseEntity<ConsentResponse> consent(
            @RequestParam String state, Principal principal, HttpServletRequest request) {
        if (!BrowserAuthorizationJourney.permitsConsent(request, state)) {
            throw unknownInteraction();
        }
        OAuth2Authorization pending = authorizations.findByToken(state, BrowserConsentProvider.STATE_TOKEN);
        if (pending == null || !pending.getPrincipalName().equals(principal.getName())) {
            throw unknownInteraction();
        }
        RegisteredClient client = clients.findById(pending.getRegisteredClientId());
        OAuth2AuthorizationRequest authorizationRequest =
                pending.getAttribute(OAuth2AuthorizationRequest.class.getName());
        if (client == null || authorizationRequest == null) {
            throw unknownInteraction();
        }
        OAuth2AuthorizationConsent existing = consents.findById(client.getId(), principal.getName());
        Set<String> previous = existing != null ? existing.getScopes() : Set.of();
        List<ScopeView> scopes = authorizationRequest.getScopes().stream()
                .sorted(Comparator.comparing((String scope) -> !OidcScopes.OPENID.equals(scope))
                        .thenComparing(Comparator.naturalOrder()))
                .map(scope -> scopeView(scope, previous.contains(scope)))
                .toList();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new ConsentResponse(client.getClientId(), client.getClientName(), state, scopes));
    }

    private ScopeView scopeView(String scope, boolean previous) {
        return switch (scope) {
            case OidcScopes.OPENID -> new ScopeView(scope, "确认登录身份", "向应用确认你已登录并提供账号标识。", true, previous);
            case "example.read" -> new ScopeView(scope, "读取示例资料", "允许应用查看此示例业务站的资料。", false, previous);
            default ->
                catalog.scope(scope)
                        .filter(ResourceScopeCatalog.Scope::enabled)
                        .map(definition ->
                                new ScopeView(scope, definition.name(), definition.description(), false, previous))
                        .orElseGet(() -> new ScopeView(scope, scope, "应用请求的访问权限。", false, previous));
        };
    }

    private static ResponseStatusException unknownInteraction() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Authorization interaction is unavailable");
    }

    record CsrfResponse(String parameterName, String token, boolean authenticated) {}

    record ConsentResponse(String clientId, String clientName, String state, List<ScopeView> scopes) {}

    record ScopeView(String id, String label, String description, boolean required, boolean previouslyGranted) {}
}
