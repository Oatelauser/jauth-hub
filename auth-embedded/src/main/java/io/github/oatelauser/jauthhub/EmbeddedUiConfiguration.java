package io.github.oatelauser.jauthhub;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.web.HttpRequestHandler;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.handler.SimpleUrlHandlerMapping;
import org.springframework.web.servlet.resource.PathResourceResolver;

/**
 * Serves the independently built Vue bundle on the isolated authentication listener.
 *
 * @author JAuth Hub contributors
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty("jauth.embedded.ui-directory")
final class EmbeddedUiConfiguration implements WebMvcConfigurer {

    private static final List<String> PAGES = List.of(
            "/",
            "/login",
            "/oauth/consent",
            "/register",
            "/register/external",
            "/register/verify",
            "/password/forgot",
            "/password/reset",
            "/account",
            "/account/connections",
            "/account/security",
            "/account/deletion",
            "/account/apps",
            "/account/applications",
            "/auth/mfa",
            "/auth/mfa/setup",
            "/developer/apps",
            "/developer/apps/new",
            "/admin",
            "/admin/accounts",
            "/admin/audit",
            "/admin/catalog",
            "/admin/providers",
            "/admin/recovery",
            "/admin/settings");
    private static final String ASSET_PATTERN = "/assets/**";
    private static final String LICENSE_PATTERN = "/licenses/**";
    private static final String READ_METHODS = "GET, HEAD";

    private final byte[] index;
    private final Path assets;
    private final Path licenses;

    EmbeddedUiConfiguration(@Value("${jauth.embedded.ui-directory}") String configuredDirectory) throws IOException {
        if (configuredDirectory.isBlank()) {
            throw new IllegalArgumentException("jauth.embedded.ui-directory must point to the built Vue directory");
        }
        Path root = Path.of(configuredDirectory).toRealPath();
        Path indexFile = root.resolve("index.html").toRealPath();
        if (!indexFile.startsWith(root) || !Files.isRegularFile(indexFile) || Files.size(indexFile) == 0) {
            throw new IllegalArgumentException("jauth.embedded.ui-directory must contain a non-empty index.html");
        }
        index = Files.readAllBytes(indexFile);
        assets = staticDirectory(root, "assets");
        Path licenseDirectory = root.resolve("licenses");
        licenses = Files.exists(licenseDirectory) ? staticDirectory(root, "licenses") : null;
    }

    @Bean
    @Order(-1)
    SecurityFilterChain embeddedUiSecurity(HttpSecurity http) throws Exception {
        var patterns = PathPatternRequestMatcher.withDefaults();
        var resourcePaths = licenses == null ? Stream.of(ASSET_PATTERN) : Stream.of(ASSET_PATTERN, LICENSE_PATTERN);
        var staticPaths = new OrRequestMatcher(Stream.concat(PAGES.stream(), resourcePaths)
                .map(patterns::matcher)
                .toList());
        http.securityMatcher(request -> readMethod(request) && staticPaths.matches(request));
        http.authorizeHttpRequests(requests -> requests.anyRequest().permitAll());
        http.sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
        http.requestCache(AbstractHttpConfigurer::disable);
        http.headers(headers -> headers.referrerPolicy(policy -> policy.policy(ReferrerPolicy.NO_REFERRER)));
        return http.build();
    }

    @Bean
    SimpleUrlHandlerMapping embeddedPageRoutes() {
        var routes = HashMap.<String, HttpRequestHandler>newHashMap(PAGES.size());
        for (String page : PAGES) {
            routes.put(page, this::writeIndex);
        }
        return new SimpleUrlHandlerMapping(routes, 1);
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        addStaticDirectory(registry, ASSET_PATTERN, assets);
        if (licenses != null) {
            addStaticDirectory(registry, LICENSE_PATTERN, licenses);
        }
    }

    private void writeIndex(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!readMethod(request)) {
            response.setHeader(HttpHeaders.ALLOW, READ_METHODS);
            response.setStatus(HttpStatus.METHOD_NOT_ALLOWED.value());
            return;
        }
        response.setContentType("text/html;charset=UTF-8");
        response.setContentLength(index.length);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        if (HttpMethod.GET.matches(request.getMethod())) {
            response.getOutputStream().write(index);
        }
    }

    private static boolean readMethod(HttpServletRequest request) {
        String method = request.getMethod();
        return HttpMethod.GET.matches(method) || HttpMethod.HEAD.matches(method);
    }

    private static Path staticDirectory(Path root, String name) throws IOException {
        Path path = root.resolve(name);
        if (!Files.isDirectory(path) || !path.equals(path.toRealPath())) {
            throw new IllegalArgumentException("Expected a static directory in the Vue build: " + name);
        }
        return path;
    }

    private static void addStaticDirectory(ResourceHandlerRegistry registry, String pattern, Path directory) {
        registry.addResourceHandler(pattern)
                .addResourceLocations(directory.toUri().toString())
                .resourceChain(false)
                .addResolver(new PathResourceResolver() {
                    @Override
                    protected Resource getResource(String resourcePath, Resource location) throws IOException {
                        Resource candidate = super.getResource(resourcePath, location);
                        if (candidate == null) {
                            return null;
                        }
                        // The framework checks the URL path; resolve filesystem links before serving bytes.
                        Path realFile = candidate.getFile().toPath().toRealPath();
                        return realFile.startsWith(directory) && Files.isRegularFile(realFile)
                                ? new FileSystemResource(realFile)
                                : null;
                    }
                });
    }
}
