package io.github.oatelauser.jauthhub;

import io.github.oatelauser.springplus.web.autoconfigure.ExceptionHandlingAutoConfiguration;
import io.github.oatelauser.springplus.web.autoconfigure.SpringPlusWebAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationExcludeFilter;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;

/**
 * Configures a dedicated JAuth servlet application context.
 *
 * @author JAuth Hub contributors
 */
// Product endpoints use Spring Plus values without its global protocol response rewriting.
@Configuration(proxyBeanMethods = false)
@EnableAutoConfiguration(
        exclude = {
            UserDetailsServiceAutoConfiguration.class,
            ExceptionHandlingAutoConfiguration.class,
            SpringPlusWebAutoConfiguration.class
        })
@ComponentScan(
        basePackageClasses = JAuthRuntimeConfiguration.class,
        excludeFilters = {
            @ComponentScan.Filter(type = FilterType.CUSTOM, classes = TypeExcludeFilter.class),
            @ComponentScan.Filter(type = FilterType.CUSTOM, classes = AutoConfigurationExcludeFilter.class)
        })
@EnableConfigurationProperties({
    AuthServerProperties.class,
    BrowserSessionPolicy.class,
    TokenLifetimePolicy.class,
    RateLimitPolicy.class
})
class JAuthRuntimeConfiguration {}
