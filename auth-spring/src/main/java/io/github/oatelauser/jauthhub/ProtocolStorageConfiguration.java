package io.github.oatelauser.jauthhub;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
class ProtocolStorageConfiguration {

    @Bean
    TokenFamilies tokenFamilies(JdbcTemplate jdbc, TokenLifetimePolicy policy, HostAccountAuthority hostAccounts) {
        return new TokenFamilies(jdbc, policy, hostAccounts);
    }

    @Bean
    OAuth2AuthorizationService authorizations(
            JdbcTemplate jdbc, RegisteredClientRepository clients, TokenFamilies families, GrantCatalogPolicy catalog) {
        return new DigestAuthorizationServiceImpl(new JdbcOAuth2AuthorizationService(jdbc, clients), families, catalog);
    }

    @Bean
    OAuth2AuthorizationConsentService consents(JdbcTemplate jdbc, RegisteredClientRepository clients) {
        return new JdbcOAuth2AuthorizationConsentService(jdbc, clients);
    }

    @Bean
    WebProtocol webProtocol(
            PlatformTransactionManager transactions,
            OAuth2AuthorizationService authorizations,
            TokenFamilies families,
            AuthorizationAccountGuard accountGuard,
            AccountGrants grants,
            GrantCatalogPolicy catalog,
            SecurityAudit audit,
            ProtocolRequestQuota quotas) {
        return new WebProtocol(
                new TransactionTemplate(transactions),
                authorizations,
                families,
                accountGuard,
                grants,
                catalog,
                audit,
                quotas);
    }
}
