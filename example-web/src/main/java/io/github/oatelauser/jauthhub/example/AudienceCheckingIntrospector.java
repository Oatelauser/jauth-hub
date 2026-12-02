package io.github.oatelauser.jauthhub.example;

import java.util.Collection;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import org.springframework.util.StringUtils;

final class AudienceCheckingIntrospector implements OpaqueTokenIntrospector {

    private final OpaqueTokenIntrospector delegate;
    private final String audience;

    AudienceCheckingIntrospector(OpaqueTokenIntrospector delegate, String audience) {
        this.delegate = delegate;
        this.audience = audience;
    }

    @Override
    public OAuth2AuthenticatedPrincipal introspect(String token) {
        OAuth2AuthenticatedPrincipal principal = delegate.introspect(token);
        if (!matchesAudience(principal.getAttribute(JwtClaimNames.AUD))) {
            throw new BadOpaqueTokenException("The access token is not valid for this API");
        }
        Object subject = principal.getAttribute(JwtClaimNames.SUB);
        if (!(subject instanceof String value) || !StringUtils.hasText(value)) {
            throw new BadOpaqueTokenException("The access token has no subject");
        }
        return principal;
    }

    private boolean matchesAudience(Object actual) {
        if (actual instanceof Collection<?> values) {
            return values.size() == 1 && values.contains(audience);
        }
        return audience.equals(actual);
    }
}
