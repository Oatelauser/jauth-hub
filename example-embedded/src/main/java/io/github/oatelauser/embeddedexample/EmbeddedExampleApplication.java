package io.github.oatelauser.embeddedexample;

import io.github.oatelauser.springplus.web.autoconfigure.ExceptionHandlingAutoConfiguration;
import io.github.oatelauser.springplus.web.autoconfigure.SpringPlusWebAutoConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;

/**
 * Example host that starts the authorization server inside its JVM.
 *
 * @author JAuth Hub contributors
 */
@SpringBootApplication(
        exclude = {
            DataSourceAutoConfiguration.class,
            SpringPlusWebAutoConfiguration.class,
            ExceptionHandlingAutoConfiguration.class
        })
@EnableConfigurationProperties(EmbeddedExampleProperties.class)
public class EmbeddedExampleApplication {

    public static void main(String[] args) {
        SpringApplication.run(EmbeddedExampleApplication.class, args);
    }
}
