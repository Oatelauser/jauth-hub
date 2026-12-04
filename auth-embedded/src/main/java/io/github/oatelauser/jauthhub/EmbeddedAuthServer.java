package io.github.oatelauser.jauthhub;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.logging.LoggingApplicationListener;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.util.StringUtils;
import org.springframework.web.context.support.StandardServletEnvironment;

/**
 * Runs the authorization server in its own servlet application context within the caller's JVM.
 *
 * @author JAuth Hub contributors
 */
public final class EmbeddedAuthServer implements AutoCloseable {

    private static final String ROOT_PATH = "/";

    private final ConfigurableApplicationContext context;
    private final int port;

    private EmbeddedAuthServer(ConfigurableApplicationContext context, int port) {
        this.context = context;
        this.port = port;
    }

    /**
     * Starts a JAuth listener configured with its own issuer, port, and storage directory.
     * It reads the supplied Spring properties and JAuth's packaged defaults.
     *
     * @param settings isolated configuration, including jauth.issuer, server.port and jauth.data-dir
     * @return the running listener, which should be closed when the host stops
     */
    public static EmbeddedAuthServer start(Map<String, Object> settings) {
        return start(settings, null);
    }

    /**
     * Starts JAuth with an optional host state source for explicitly bound accounts.
     *
     * @param settings isolated JAuth configuration
     * @param accountState committed account state supplied by the host, or null for a local-only deployment
     * @return the running listener
     */
    public static EmbeddedAuthServer start(Map<String, Object> settings, HostAccountStateSource accountState) {
        return start(settings, accountState, null);
    }

    /**
     * Starts JAuth with a host password verifier for accounts explicitly provisioned to use it.
     *
     * @param settings isolated JAuth configuration
     * @param accountState committed host account state, required when a verifier is supplied
     * @param passwordVerifier committed host password verification, or null to omit it
     * @return the running listener
     */
    public static EmbeddedAuthServer start(
            Map<String, Object> settings,
            HostAccountStateSource accountState,
            HostAccountPasswordVerifier passwordVerifier) {
        if (passwordVerifier != null && accountState == null) {
            throw new IllegalArgumentException("Host password verification requires a host account state source");
        }
        requireSetting(settings, "jauth.issuer");
        requireSetting(settings, "server.port");
        requireSetting(settings, "jauth.data-dir");
        var application = new SpringApplication(AuthRuntimeConfiguration.class);
        application.setWebApplicationType(WebApplicationType.SERVLET);
        application.setEnvironment(isolatedEnvironment(settings));
        application.setRegisterShutdownHook(false);
        // Boot's logging listener configures and cleans up process-wide logger state.
        application.setListeners(application.getListeners().stream()
                .filter(listener -> !(listener instanceof LoggingApplicationListener))
                .toList());
        application.addInitializers(context -> {
            var environment = context.getEnvironment();
            requireRootPath(environment, "server.servlet.context-path");
            requireRootPath(environment, "spring.mvc.servlet.path");
            new SessionStoreConfiguration().postProcessEnvironment(environment, application);
            RestoreMaintenanceGate.requireNormalMode(environment);
            if (accountState != null) {
                context.getBeanFactory().registerSingleton("hostAccountStateSource", accountState);
            }
            if (passwordVerifier != null) {
                context.getBeanFactory().registerSingleton("hostAccountPasswordVerifier", passwordVerifier);
            }
        });

        var started = application.run();
        if (started instanceof ServletWebServerApplicationContext servlet) {
            var server = servlet.getWebServer();
            if (server != null && server.getPort() > 0) {
                return new EmbeddedAuthServer(servlet, server.getPort());
            }
        }
        started.close();
        throw new IllegalStateException("JAuth must start an embedded servlet web server");
    }

    /**
     * Returns the local listening port, including the port assigned if server.port is zero.
     *
     * @return the bound HTTP port
     */
    public int port() {
        return port;
    }

    /**
     * Binds an existing JAuth account to a host account. Call only from trusted host code
     * after committing the host account. A new binding revokes the account's existing access.
     *
     * @param subject the stable JAuth subject
     * @param hostAccountId the immutable identifier in the host's own account directory
     */
    public void bindAccount(String subject, String hostAccountId) {
        context.getBean(HostAccountAuthority.class).bind(subject, hostAccountId);
    }

    /**
     * Creates and binds an ordinary JAuth account from trusted administrative host code.
     * The caller must authorize the operation and commit the host account before calling.
     * Retrying a matching request returns the original subject without updating its credentials.
     *
     * @param requestId a random UUID persisted by the host and reused only for retries of this request
     * @param hostAccountId the immutable identifier of the active host account
     * @param username the new JAuth login name
     * @param initialPassword the new JAuth password
     * @param verifiedEmail a host-verified contact address, or null under the no-mail policy
     * @return the stable JAuth subject
     */
    public String provisionAccount(
            UUID requestId, String hostAccountId, String username, String initialPassword, String verifiedEmail) {
        return context.getBean(HostAccountProvisioning.class)
                .provision(requestId, hostAccountId, username, initialPassword, verifiedEmail);
    }

    /**
     * Creates and binds an ordinary JAuth account whose password is verified by the host.
     * Call from authorized host administration code after committing the host account.
     *
     * @param requestId the random UUID persisted and reused for retries of this request
     * @param hostAccountId the immutable identifier of the active host account
     * @param username the new JAuth login name
     * @param verifiedEmail a host-verified address, or null under the no-mail policy
     * @return the stable JAuth subject
     */
    public String provisionHostPasswordAccount(
            UUID requestId, String hostAccountId, String username, String verifiedEmail) {
        return context.getBean(HostAccountProvisioning.class)
                .provisionUsingHostPassword(requestId, hostAccountId, username, verifiedEmail);
    }

    @Override
    public void close() {
        context.close();
    }

    private static StandardServletEnvironment isolatedEnvironment(Map<String, Object> settings) {
        var config = new HashMap<>(settings);
        config.put("spring.config.location", "classpath:/jauth-runtime.yaml");
        // Boot binds spring.main during run, after the programmatic shutdown hook setting.
        config.put("spring.main.register-shutdown-hook", false);
        // The same classpath can contain the Starter. Only the host context may launch it.
        config.put("jauth.embedded.enabled", false);
        // The authentication listener exposes only its explicit frontend resource handlers.
        config.put("spring.web.resources.add-mappings", false);
        var environment = new StandardServletEnvironment();
        var sources = environment.getPropertySources();
        // Host process settings such as SERVER_PORT and SPRING_DATASOURCE_URL belong to the host.
        sources.remove(StandardServletEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        sources.remove(StandardServletEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        sources.addFirst(new MapPropertySource("jauthEmbeddedSettings", config));
        return environment;
    }

    private static void requireSetting(Map<String, Object> settings, String name) {
        if (!StringUtils.hasText(Objects.toString(settings.get(name), ""))) {
            throw new IllegalArgumentException("Embedded JAuth requires " + name);
        }
    }

    private static void requireRootPath(Environment environment, String name) {
        String path = environment.getProperty(name, "");
        if (!path.isEmpty() && !ROOT_PATH.equals(path)) {
            throw new IllegalArgumentException("Embedded JAuth requires the root path for " + name);
        }
    }
}
