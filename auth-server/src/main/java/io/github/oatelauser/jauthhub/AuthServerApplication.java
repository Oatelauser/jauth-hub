package io.github.oatelauser.jauthhub;

import io.github.oatelauser.springplus.web.autoconfigure.ExceptionHandlingAutoConfiguration;
import io.github.oatelauser.springplus.web.autoconfigure.SpringPlusWebAutoConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

/**
 * Standalone entry point for the authorization server.
 *
 * @author JAuth Hub contributors
 */
// Product endpoints use Spring Plus response values and authorization annotations without global MVC rewriting.
@SpringBootApplication(
        exclude = {
            UserDetailsServiceAutoConfiguration.class,
            ExceptionHandlingAutoConfiguration.class,
            SpringPlusWebAutoConfiguration.class
        })
@EnableConfigurationProperties({
    AuthServerProperties.class,
    BrowserSessionPolicy.class,
    TokenLifetimePolicy.class,
    RateLimitPolicy.class
})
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
