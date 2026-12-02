package io.github.oatelauser.jauthhub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

class SessionStoreConfigurationTest {

    @Test
    void defaultsToJdbcAndKeepsOtherAutoConfigurationExclusions() {
        var environment = configured(Map.of(
                "JAUTH_REDIS_URL", "redis://unused.invalid",
                "spring.autoconfigure.exclude", "example.CustomAutoConfiguration"));
        assertThat(environment.getProperty("spring.autoconfigure.exclude"))
                .contains("example.CustomAutoConfiguration", "DataRedisAutoConfiguration")
                .doesNotContain("JdbcSessionAutoConfiguration");
        assertThat(environment.getProperty("spring.data.redis.url")).isNull();
    }

    @Test
    void selectsRedisWithTlsAndKeepsCustomReadinessIndicators() {
        var environment = configured(Map.of(
                "JAUTH_SESSION_STORE", "redis",
                "JAUTH_REDIS_URL", "rediss://redis.example.test/2",
                "management.endpoint.health.group.readiness.include", "mail,db"));
        assertThat(environment.getProperty("spring.autoconfigure.exclude")).contains("JdbcSessionAutoConfiguration");
        assertThat(environment.getProperty("spring.data.redis.url")).isEqualTo("rediss://redis.example.test:6379/2");
        assertThat(environment.getProperty("spring.data.redis.ssl.enabled")).isEqualTo("true");
        assertThat(environment.getProperty("management.endpoint.health.group.readiness.include"))
                .contains("mail", "db", "readinessState", "redis");
    }

    @Test
    void validatesTheStoreAndDoesNotExposeMalformedConnectionValues() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> configured(Map.of("JAUTH_SESSION_STORE", "unknown")))
                .withMessageContaining("JAUTH_SESSION_STORE");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> configured(Map.of("JAUTH_SESSION_STORE", "redis")))
                .withMessageContaining("JAUTH_REDIS_URL");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> configured(Map.of(
                        "JAUTH_SESSION_STORE", "redis",
                        "JAUTH_REDIS_URL", "rediss://user:fixture@redis.example.test/invalid")))
                .withMessageContaining("JAUTH_REDIS_URL")
                .withMessageNotContaining("fixture");
    }

    @Test
    void usesTheSameNamespaceOnlyForTheSameIssuer() {
        var first = namespace("https://auth-a.example.test");
        assertThat(first).isEqualTo(namespace("https://auth-a.example.test"));
        assertThat(first).isNotEqualTo(namespace("https://auth-b.example.test"));
        assertThat(first).startsWith("jauth:session:");
    }

    private static String namespace(String issuer) {
        return configured(Map.of(
                        "JAUTH_SESSION_STORE",
                        "redis",
                        "JAUTH_REDIS_URL",
                        "redis://localhost:6379",
                        "jauth.issuer",
                        issuer))
                .getProperty("spring.session.data.redis.namespace");
    }

    private static StandardEnvironment configured(Map<String, Object> values) {
        var environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("session-test", values));
        new SessionStoreConfiguration().postProcessEnvironment(environment, new SpringApplication());
        return environment;
    }
}
