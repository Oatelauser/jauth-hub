package io.github.oatelauser.jauthhub.example;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;

class AudienceCheckingIntrospectorTest {

    private static final String EXPECTED_AUDIENCE = "example-api";
    private static final String SAMPLE_TOKEN = "sample-token";

    @Test
    void requiresTheRegisteredAudience() {
        var valid = new DefaultOAuth2AuthenticatedPrincipal(
                Map.of("sub", "subject-1", "aud", List.of(EXPECTED_AUDIENCE)), List.of());
        assertThat(new AudienceCheckingIntrospector(token -> valid, EXPECTED_AUDIENCE).introspect(SAMPLE_TOKEN))
                .isSameAs(valid);
    }

    @Test
    void rejectsMissingWrongOrMultipleAudiences() {
        assertRejected(Map.of("sub", "subject-1"));
        assertRejected(Map.of("sub", "subject-1", "aud", List.of("another-api")));
        assertRejected(Map.of("sub", "subject-1", "aud", List.of(EXPECTED_AUDIENCE, "another-api")));
    }

    @Test
    void rejectsTokensWithoutAnEndUserSubject() {
        assertRejected(Map.of("aud", List.of(EXPECTED_AUDIENCE)));
    }

    private void assertRejected(Map<String, Object> claims) {
        var principal = new DefaultOAuth2AuthenticatedPrincipal("candidate", claims, List.of());
        var introspector = new AudienceCheckingIntrospector(token -> principal, EXPECTED_AUDIENCE);
        assertThatThrownBy(() -> introspector.introspect(SAMPLE_TOKEN)).isInstanceOf(BadOpaqueTokenException.class);
    }
}
