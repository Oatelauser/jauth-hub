package io.github.oatelauser.jauthhub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

class ManagedClientRegistryIntegrationTest {

    private static final String ADMIN = "admin";
    private static final String DEVELOPER = "developer";
    private static final String OTHER = "other";
    private static final String OPENID = "openid";
    private static final String PROFILE = "profile";
    private static final String BILLING = "billing-api";
    private static final String BILLING_READ = "billing.read";
    private static final String CALLBACK = "https://app.example.test/oidc/callback";
    private static final String LOOPBACK = "http://127.0.0.1:8082/oidc/callback";
    private static final String POSTGRES_URL = "JAUTH_TEST_POSTGRES_URL";
    private static final long TIMEOUT_SECONDS = 10L;

    private Flyway database;
    private JdbcTemplate jdbc;
    private AnnotationConfigApplicationContext context;
    private ManagedClientStore store;
    private ResourceScopeCatalog catalog;
    private DeveloperAccess access;
    private boolean postgres;

    @BeforeEach
    void setup() {
        DriverManagerDataSource dataSource = dataSource();
        database.migrate();
        jdbc = new JdbcTemplate(dataSource);
        context = newContext(false);
        store = context.getBean(ManagedClientStore.class);
        catalog = context.getBean(ResourceScopeCatalog.class);
        access = context.getBean(DeveloperAccess.class);
        registerAccount(ADMIN, true, false);
        registerAccount(DEVELOPER, false, true);
        registerAccount(OTHER, false, false);
    }

    @AfterEach
    void close() {
        if (context != null) {
            context.close();
        }
        if (postgres && database != null) {
            database.clean();
        } else if (jdbc != null) {
            jdbc.execute("shutdown");
        }
    }

    @Test
    void storesPublicAndConfidentialClientsWithExactCallbacks() {
        var publicApp = store.create(DEVELOPER, draft(ManagedClientStore.Kind.PUBLIC, Set.of(CALLBACK, LOOPBACK)));
        var confidential = store.create(DEVELOPER, draft(ManagedClientStore.Kind.CONFIDENTIAL, Set.of(CALLBACK)));
        assertThat(publicApp.secret()).isNull();
        assertThat(store.activeCredentialHashes(publicApp.client().id())).isEmpty();
        assertThat(store.byClientId(publicApp.client().clientId()).orElseThrow().redirectUris())
                .containsExactlyInAnyOrder(CALLBACK, LOOPBACK);
        assertThat(confidential.client().clientId())
                .isNotEqualTo(publicApp.client().clientId());
        String value = confidential.secret().value();
        assertThat(store.activeCredentialHashes(confidential.client().id()))
                .singleElement()
                .satisfies(encoded -> assertThat(secretMatches(value, encoded)).isTrue());
        assertThat(confidential.toString()).doesNotContain(value);
        assertThat(store.listOwned(DEVELOPER)).hasSize(2);
    }

    @Test
    void enforcesCallbackPolicyAndScopeAudience() {
        for (String invalid : Set.of(
                "https://app.example.test/*",
                "https://app.example.test/%2A",
                "https://app.example.test/callback#fragment",
                "https://user@app.example.test/callback",
                "http://localhost.example.test/callback",
                "https://app.example.test:0/callback")) {
            assertReason(
                    () -> store.create(DEVELOPER, draft(ManagedClientStore.Kind.PUBLIC, Set.of(invalid))),
                    ClientRegistryException.Reason.INVALID_REDIRECTS);
        }
        assertReason(
                () -> ManagedOauthInput.checkRedirect(LOOPBACK, false),
                ClientRegistryException.Reason.INVALID_REDIRECTS);
        assertReason(
                () -> store.create(
                        DEVELOPER,
                        new ManagedClientStore.ClientDraft(
                                "Unknown audience",
                                ManagedClientStore.Kind.PUBLIC,
                                "missing",
                                Set.of(CALLBACK),
                                Set.of(OPENID))),
                ClientRegistryException.Reason.INVALID_RESOURCE);

        var resource = catalog.createResource(ADMIN, BILLING, "Billing API");
        var scope = catalog.createScope(ADMIN, BILLING_READ, BILLING, "Read invoices", "Read authorized invoices.");
        assertThat(catalog.byClientId(resource.resource().introspectionClientId()))
                .contains(resource.resource());
        String hash = catalog.resourceCredentialHash(BILLING).orElseThrow();
        assertThat(secretMatches(resource.secret().value(), hash)).isTrue();
        assertThat(catalog.scopes(BILLING)).contains(scope);
        assertReason(
                () -> store.create(
                        DEVELOPER,
                        new ManagedClientStore.ClientDraft(
                                "Wrong scope",
                                ManagedClientStore.Kind.PUBLIC,
                                BILLING,
                                Set.of(CALLBACK),
                                Set.of(OPENID, PROFILE))),
                ClientRegistryException.Reason.INVALID_SCOPES);
        var valid = store.create(
                DEVELOPER,
                new ManagedClientStore.ClientDraft(
                        "Billing",
                        ManagedClientStore.Kind.PUBLIC,
                        BILLING,
                        Set.of(CALLBACK),
                        Set.of(OPENID, BILLING_READ)));
        assertThat(valid.client().resourceId()).isEqualTo(BILLING);
        assertThat(valid.client().scopes()).containsExactlyInAnyOrder(OPENID, BILLING_READ);
    }

    @Test
    void developerRevocationPreservesClientAndBlocksOwnerMutations() {
        var client = store.create(DEVELOPER, draft(ManagedClientStore.Kind.CONFIDENTIAL, Set.of(CALLBACK)))
                .client();
        assertThat(access.setDeveloper(ADMIN, OTHER, true)).isTrue();
        assertThat(store.owned(OTHER, client.id())).isEmpty();
        assertReason(() -> store.rotateSecret(OTHER, client.id()), ClientRegistryException.Reason.NOT_FOUND);
        assertThat(access.setDeveloper(ADMIN, DEVELOPER, false)).isTrue();
        assertThat(access.canManage(DEVELOPER)).isFalse();
        assertReason(
                () -> store.update(
                        DEVELOPER,
                        client.id(),
                        new ManagedClientStore.ClientUpdate("Changed", Set.of(CALLBACK), Set.of(OPENID))),
                ClientRegistryException.Reason.FORBIDDEN);
        assertThat(store.byId(client.id())).contains(client);
        assertThat(store.activeCredentialHashes(client.id())).hasSize(1);
    }

    @Test
    void canOpenOwnApplicationManagementWithoutGrantingAdministration() {
        assertThat(access.canManage(OTHER)).isFalse();
        try (var open = newContext(true)) {
            var alternate = open.getBean(ManagedClientStore.class);
            var client = alternate
                    .create(OTHER, draft(ManagedClientStore.Kind.PUBLIC, Set.of(CALLBACK)))
                    .client();
            assertThat(alternate.owned(OTHER, client.id())).contains(client);
            assertReason(
                    () -> open.getBean(ResourceScopeCatalog.class).createResource(OTHER, BILLING, "Billing"),
                    ClientRegistryException.Reason.FORBIDDEN);
        }
    }

    @Test
    void rotatesWithAnOverlapThenReplacesBothPriorCredentials() {
        var issued = store.create(DEVELOPER, draft(ManagedClientStore.Kind.CONFIDENTIAL, Set.of(CALLBACK)));
        String id = issued.client().id();
        var rotated = store.rotateSecret(DEVELOPER, id);
        var current = store.credentialStatus(DEVELOPER, id);
        assertThat(current.currentIssuedAt()).isNotNull();
        assertThat(Duration.between(current.previousValidUntil(), rotated.previousValidUntil())
                        .abs())
                .isLessThan(Duration.ofMillis(1));
        assertThat(store.activeCredentialHashes(id))
                .hasSize(2)
                .anyMatch(hash -> secretMatches(issued.secret().value(), hash))
                .anyMatch(hash -> secretMatches(rotated.value(), hash));
        assertReason(() -> store.rotateSecret(DEVELOPER, id), ClientRegistryException.Reason.ROTATION_IN_PROGRESS);
        jdbc.update("""
                update jauth_oauth_client_credential set expires_at = ? where client_id = ? and slot = 'previous'
                """, OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(1), id);
        assertThat(store.activeCredentialHashes(id))
                .singleElement()
                .satisfies(
                        hash -> assertThat(secretMatches(rotated.value(), hash)).isTrue());

        var replacement = store.replaceSecret(ADMIN, id);
        var disabled = store.byId(id).orElseThrow();
        assertThat(disabled.enabled()).isFalse();
        assertThat(disabled.securityVersion()).isEqualTo(1);
        assertThat(store.activeCredentialHashes(id)).isEmpty();
        assertThat(store.setEnabled(ADMIN, id, true)).isTrue();
        assertThat(store.byId(id).orElseThrow().securityVersion()).isEqualTo(2);
        assertThat(store.activeCredentialHashes(id))
                .singleElement()
                .satisfies(hash ->
                        assertThat(secretMatches(replacement.value(), hash)).isTrue());
    }

    @Test
    void incrementsVersionsWhenScopeOrRedirectIsRemoved() {
        var input = new ManagedClientStore.ClientDraft(
                "Profile",
                ManagedClientStore.Kind.PUBLIC,
                ResourceScopeCatalog.USERINFO,
                Set.of(CALLBACK, LOOPBACK),
                Set.of(OPENID, PROFILE));
        var issued = store.create(DEVELOPER, input).client();
        var changed = store.update(
                DEVELOPER,
                issued.id(),
                new ManagedClientStore.ClientUpdate("Profile", Set.of(CALLBACK), Set.of(OPENID, PROFILE)));
        assertThat(changed.securityVersion()).isEqualTo(1);
        assertThat(catalog.setScopeEnabled(ADMIN, PROFILE, false)).isTrue();
        assertThat(catalog.scopes(ResourceScopeCatalog.USERINFO)).noneMatch(scope -> PROFILE.equals(scope.id()));
        assertThat(catalog.scope(PROFILE).orElseThrow().securityVersion()).isEqualTo(1);
        assertThat(catalog.setScopeEnabled(ADMIN, PROFILE, true)).isTrue();
        assertThat(catalog.scope(PROFILE).orElseThrow().securityVersion()).isEqualTo(2);
        assertThat(store.update(
                                DEVELOPER,
                                issued.id(),
                                new ManagedClientStore.ClientUpdate("Profile", Set.of(CALLBACK), Set.of(OPENID)))
                        .securityVersion())
                .isEqualTo(2);
    }

    @Test
    void enforcesTheOwnerQuotaAcrossParallelCreates() throws Exception {
        store.create(DEVELOPER, draft(ManagedClientStore.Kind.PUBLIC, Set.of(CALLBACK)));
        var barrier = new CyclicBarrier(2);
        try (var pool = new ThreadPoolExecutor(
                2,
                2,
                0L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(2),
                Thread.ofPlatform().name("managed-client-registry-test-", 0).factory())) {
            var first = pool.submit(() -> createAtQuota(barrier));
            var second = pool.submit(() -> createAtQuota(barrier));
            assertThat(List.of(
                            first.get(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                            second.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        }
        assertThat(store.listOwned(DEVELOPER)).hasSize(2);
    }

    private boolean createAtQuota(CyclicBarrier barrier) throws Exception {
        barrier.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        try {
            store.create(DEVELOPER, draft(ManagedClientStore.Kind.PUBLIC, Set.of(CALLBACK)));
            return true;
        } catch (ClientRegistryException rejected) {
            assertThat(rejected.reason()).isEqualTo(ClientRegistryException.Reason.QUOTA_EXCEEDED);
            return false;
        }
    }

    private AnnotationConfigApplicationContext newContext(boolean openManagement) {
        var spring = new AnnotationConfigApplicationContext();
        spring.getEnvironment()
                .getPropertySources()
                .addFirst(new MapPropertySource(
                        "managed-client-test", Map.of("jauth.developer.open-management", openManagement)));
        spring.registerBean(JdbcTemplate.class, () -> jdbc);
        spring.registerBean(PlatformTransactionManager.class, () -> new JdbcTransactionManager(jdbc.getDataSource()));
        spring.registerBean(PasswordEncoder.class, () -> new BCryptPasswordEncoder(4));
        spring.register(
                Transactions.class, DeveloperAccess.class, ManagedClientCredentials.class, ResourceScopeCatalog.class);
        spring.registerBean(
                ManagedClientStore.class,
                () -> new ManagedClientStore(
                        jdbc,
                        spring.getBean(DeveloperAccess.class),
                        spring.getBean(ResourceScopeCatalog.class),
                        spring.getBean(ManagedClientCredentials.class),
                        true,
                        2));
        spring.refresh();
        return spring;
    }

    private DriverManagerDataSource dataSource() {
        String url = System.getenv(POSTGRES_URL);
        postgres = url != null && url.startsWith("jdbc:postgresql:");
        if (!postgres) {
            var source =
                    new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
            database = Flyway.configure()
                    .dataSource(source)
                    .locations("classpath:jauth/db/migration/h2")
                    .load();
            return source;
        }
        String schema = "jauth_registry_" + UUID.randomUUID().toString().replace("-", "");
        String separator = url.contains("?") ? "&" : "?";
        var source = new DriverManagerDataSource(
                url + separator + "currentSchema=" + schema,
                System.getenv("JAUTH_TEST_POSTGRES_USERNAME"),
                System.getenv("JAUTH_TEST_POSTGRES_PASSWORD"));
        database = Flyway.configure()
                .dataSource(source)
                .schemas(schema)
                .defaultSchema(schema)
                .cleanDisabled(false)
                .locations("classpath:jauth/db/migration/postgresql")
                .load();
        return source;
    }

    private void registerAccount(String id, boolean admin, boolean developer) {
        jdbc.update("""
                insert into jauth_local_account (id, username, enabled, is_admin, is_developer)
                values (?, ?, true, ?, ?)
                """, id, id, admin, developer);
    }

    private static ManagedClientStore.ClientDraft draft(ManagedClientStore.Kind kind, Set<String> redirects) {
        return new ManagedClientStore.ClientDraft(
                "Example Web", kind, ResourceScopeCatalog.USERINFO, redirects, Set.of(OPENID));
    }

    private static void assertReason(Runnable action, ClientRegistryException.Reason reason) {
        assertThatExceptionOfType(ClientRegistryException.class)
                .isThrownBy(action::run)
                .satisfies(exception -> assertThat(exception.reason()).isEqualTo(reason));
    }

    private static boolean secretMatches(String value, String hash) {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder().matches(value, hash);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class Transactions {}
}
