package io.github.oatelauser.jauthhub;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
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

    @Override
    public void close() {
        context.close();
    }

    private static StandardServletEnvironment isolatedEnvironment(Map<String, Object> settings) {
        var config = new HashMap<>(settings);
        config.put("spring.config.location", "classpath:/jauth-runtime.yaml");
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
