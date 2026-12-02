package io.github.oatelauser.jauthhub.example;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Entry point for the example business application and its protected API.
 *
 * @author JAuth Hub contributors
 */
@SpringBootApplication
public class ExampleWebApplication {

    public static void main(String[] args) {
        SpringApplication.run(ExampleWebApplication.class, args);
    }
}
