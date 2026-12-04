package io.github.oatelauser.jauthhub;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Selects the one session repository before Boot evaluates its auto-configurations.
 *
 * @author JAuth Hub contributors
 */
@Order(ConfigDataEnvironmentPostProcessor.ORDER + 1)
public final class SessionStoreConfiguration implements EnvironmentPostProcessor {

    private static final String EXCLUDE = "spring.autoconfigure.exclude";
    private static final String JDBC = "jdbc";
    private static final String REDIS = "redis";
    private static final String REDISS = "rediss";
    private static final String REDIS_CONNECT_TIMEOUT = "spring.data.redis.connect-timeout";
    private static final String REDIS_COMMAND_TIMEOUT = "spring.data.redis.timeout";
    private static final String READINESS = "management.endpoint.health.group.readiness.include";
    private static final String REDIS_DATA_PACKAGE = "org.springframework.boot.data.redis.autoconfigure.";
    private static final String REDIS_DATA_AUTO = REDIS_DATA_PACKAGE + "DataRedisAutoConfiguration";
    private static final String REDIS_SESSION_AUTO =
            "org.springframework.boot.session.data.redis.autoconfigure.SessionDataRedisAutoConfiguration";
    private static final String JDBC_SESSION_AUTO =
            "org.springframework.boot.session.jdbc.autoconfigure.JdbcSessionAutoConfiguration";
    private static final int DEFAULT_REDIS_PORT = 6379;
    private static final int MAX_PORT = 65535;

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        var store =
                environment.getProperty("JAUTH_SESSION_STORE", environment.getProperty("jauth.session.store", JDBC));
        var exclusions = configuredList(environment, EXCLUDE);
        var settings = LinkedHashMap.<String, Object>newLinkedHashMap(10);
        if (JDBC.equals(store)) {
            requireIncluded(exclusions, JDBC_SESSION_AUTO);
            exclusions.addAll(List.of(
                    REDIS_DATA_AUTO,
                    REDIS_DATA_PACKAGE + "DataRedisReactiveAutoConfiguration",
                    REDIS_DATA_PACKAGE + "DataRedisRepositoriesAutoConfiguration",
                    REDIS_SESSION_AUTO));
        } else if (REDIS.equals(store)) {
            requireIncluded(exclusions, REDIS_DATA_AUTO);
            requireIncluded(exclusions, REDIS_SESSION_AUTO);
            exclusions.add(JDBC_SESSION_AUTO);
            configureRedis(environment, settings);
        } else {
            throw new IllegalArgumentException("JAUTH_SESSION_STORE must be jdbc or redis");
        }
        settings.put(EXCLUDE, String.join(",", exclusions));
        environment.getPropertySources().addFirst(new MapPropertySource("jauthSessionStore", settings));
    }

    private static void configureRedis(ConfigurableEnvironment environment, Map<String, Object> settings) {
        var redis = redisUri(environment.getProperty("JAUTH_REDIS_URL", environment.getProperty("jauth.redis.url")));
        settings.put("spring.data.redis.url", redis.toASCIIString());
        if (REDISS.equals(redis.getScheme())) {
            settings.put("spring.data.redis.ssl.enabled", true);
        }
        settings.put(REDIS_CONNECT_TIMEOUT, environment.getProperty(REDIS_CONNECT_TIMEOUT, "3s"));
        settings.put(REDIS_COMMAND_TIMEOUT, environment.getProperty(REDIS_COMMAND_TIMEOUT, "3s"));
        var issuer = environment.getProperty("jauth.issuer", "http://localhost:5173");
        settings.put(
                "spring.session.data.redis.namespace",
                "jauth:session:" + DigestAuthorizationServiceImpl.digest(issuer));
        // Direct session lookup and native expiry do not need keyspace notifications or Redis CONFIG permissions.
        settings.put("spring.session.data.redis.repository-type", "default");
        settings.put("management.health.redis.enabled", true);
        var indicators = configuredList(environment, READINESS);
        indicators.addAll(List.of("readinessState", "db", REDIS));
        settings.put(READINESS, String.join(",", indicators));
    }

    private static URI redisUri(String url) {
        if (url == null || url.isBlank()) {
            throw invalidRedisUrl();
        }
        try {
            var uri = new URI(url);
            validateRedisUri(uri);
            return uri.getPort() > 0
                    ? uri
                    : new URI(
                            uri.getScheme(),
                            uri.getUserInfo(),
                            uri.getHost(),
                            DEFAULT_REDIS_PORT,
                            uri.getPath(),
                            null,
                            null);
        } catch (URISyntaxException | IllegalArgumentException ex) {
            // URI syntax errors can embed the URL, including its credentials.
            throw invalidRedisUrl();
        }
    }

    private static void validateRedisUri(URI uri) {
        boolean supportedScheme = REDIS.equals(uri.getScheme()) || REDISS.equals(uri.getScheme());
        boolean supportedAuthority = uri.getHost() != null && uri.getPort() != 0 && uri.getPort() <= MAX_PORT;
        if (!supportedScheme || !supportedAuthority || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw invalidRedisUrl();
        }
        String database = uri.getPath();
        if (database != null && database.length() > 1 && Integer.parseInt(database.substring(1)) < 0) {
            throw invalidRedisUrl();
        }
    }

    private static IllegalArgumentException invalidRedisUrl() {
        return new IllegalArgumentException("JAUTH_REDIS_URL must be a redis:// or rediss:// server URL");
    }

    private static Set<String> configuredList(ConfigurableEnvironment environment, String key) {
        var configured =
                Binder.get(environment).bind(key, Bindable.listOf(String.class)).orElseGet(List::of);
        return new LinkedHashSet<>(configured);
    }

    private static void requireIncluded(Set<String> exclusions, String configuration) {
        if (exclusions.contains(configuration)) {
            throw new IllegalArgumentException(
                    "Auto-configuration exclusions disable the selected JAuth session store");
        }
    }
}
