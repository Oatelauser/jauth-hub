package io.github.oatelauser.embeddedexample;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OAuth2IntrospectionException;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class EmbeddedWorkbenchController {

    private final OAuth2AuthorizedClientRepository clients;
    private final OpaqueTokenIntrospector introspector;

    EmbeddedWorkbenchController(OAuth2AuthorizedClientRepository clients, OpaqueTokenIntrospector introspector) {
        this.clients = clients;
        this.introspector = introspector;
    }

    @GetMapping("/workbench/me")
    ResponseEntity<WorkIdentity> profile(OAuth2AuthenticationToken authentication, HttpServletRequest request) {
        if (authentication == null || !(authentication.getPrincipal() instanceof OidcUser user)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        OAuth2AuthorizedClient client =
                clients.loadAuthorizedClient(EmbeddedExampleConfiguration.REGISTRATION, authentication, request);
        if (client == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return readIdentity(client, user);
    }

    private ResponseEntity<WorkIdentity> readIdentity(OAuth2AuthorizedClient client, OidcUser user) {
        String subject = user.getSubject();
        var issuer = user.getIssuer();
        if (subject == null || issuer == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        try {
            var grant = introspector.introspect(client.getAccessToken().getTokenValue());
            if (!subject.equals(grant.getAttribute(JwtClaimNames.SUB))
                    || !List.of(EmbeddedExampleConfiguration.AUDIENCE).equals(grant.getAttribute(JwtClaimNames.AUD))) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
            }
            boolean canRead = grant.getAuthorities().stream()
                    .anyMatch(authority ->
                            ("SCOPE_" + EmbeddedExampleConfiguration.READ_SCOPE).equals(authority.getAuthority()));
            if (!canRead) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
            }
            return ResponseEntity.ok(new WorkIdentity(issuer.toExternalForm(), subject));
        } catch (BadOpaqueTokenException exception) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        } catch (OAuth2IntrospectionException exception) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
    }

    record WorkIdentity(String issuer, String subject) {}
}
