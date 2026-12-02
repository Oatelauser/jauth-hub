package io.github.oatelauser.jauthhub;

import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.web.header.writers.CacheControlHeadersWriter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.util.StringUtils;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SigningKeyProperties.class)
@EnableScheduling
class SigningKeyConfiguration {

    private static final PathPatternRequestMatcher JWKS =
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/oauth2/jwks");
    private static final CacheControlHeadersWriter DEFAULT_CACHE = new CacheControlHeadersWriter();
    private static final String JWKS_CACHE_CONTROL =
            CacheControl.maxAge(SigningKeyProperties.JWKS_CACHE).cachePublic().getHeaderValue();

    @Bean
    @DependsOn("restoreMaintenanceGate")
    SigningKeyLifecycle signingKeyLifecycle(
            AuthServerProperties server,
            SigningKeyProperties properties,
            SigningKeyStore store,
            PlatformTransactionManager transactions) {
        return new SigningKeyLifecycle(server, properties, store, transactions, Clock.systemUTC());
    }

    @Bean
    JWKSource<SecurityContext> signingKeys(SigningKeyLifecycle lifecycle) {
        return (selector, context) -> selector.select(lifecycle.publishedKeys());
    }

    @Bean
    JwtEncoder jwtEncoder(SigningKeyLifecycle lifecycle) {
        return lifecycle::encode;
    }

    @Bean
    HealthIndicator signingHealthIndicator(SigningKeyLifecycle lifecycle) {
        return lifecycle::health;
    }

    static void writeProtocolCache(HttpServletRequest request, HttpServletResponse response) {
        if (JWKS.matches(request)
                && response.getStatus() == HttpServletResponse.SC_OK
                && StringUtils.startsWithIgnoreCase(response.getContentType(), MediaType.APPLICATION_JSON_VALUE)) {
            response.setHeader(HttpHeaders.CACHE_CONTROL, JWKS_CACHE_CONTROL);
            return;
        }
        DEFAULT_CACHE.writeHeaders(request, response);
    }
}
