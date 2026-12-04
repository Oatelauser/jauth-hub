package io.github.oatelauser.jauthstarter;

import io.github.oatelauser.jauthhub.EmbeddedAuthServer;
import io.github.oatelauser.jauthhub.HostAccountPasswordVerifier;
import io.github.oatelauser.jauthhub.HostAccountStateSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;

/**
 * Attaches the isolated authentication listener to the Boot host lifecycle.
 *
 * @author JAuth Hub contributors
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "jauth.embedded", name = "enabled", havingValue = "true")
@ConditionalOnMissingBean(EmbeddedAuthServer.class)
@EnableConfigurationProperties(EmbeddedStarterProperties.class)
public class EmbeddedAuthAutoConfiguration {

    @Bean(destroyMethod = "close")
    @Lazy(false)
    EmbeddedAuthServer embeddedAuthServer(
            EmbeddedStarterProperties properties,
            ObjectProvider<HostAccountStateSource> accounts,
            ObjectProvider<HostAccountPasswordVerifier> passwords) {
        return EmbeddedAuthServer.start(
                properties.listenerSettings(), accounts.getIfAvailable(), passwords.getIfAvailable());
    }
}
