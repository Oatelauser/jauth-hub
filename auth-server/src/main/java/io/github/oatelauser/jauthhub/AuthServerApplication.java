package io.github.oatelauser.jauthhub;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.context.annotation.Import;

/**
 * Standalone entry point for the authorization server.
 *
 * @author JAuth Hub contributors
 */
@SpringBootConfiguration
@Import(JAuthRuntimeConfiguration.class)
public class AuthServerApplication {

    public static void main(String[] args) {
        if (RestoreCommand.matches(args)) {
            RestoreCommand.run(args);
            return;
        }
        var app = new SpringApplication(AuthServerApplication.class);
        app.addInitializers(context -> RestoreMaintenanceGate.requireNormalMode(context.getEnvironment()));
        app.run(args);
    }
}
