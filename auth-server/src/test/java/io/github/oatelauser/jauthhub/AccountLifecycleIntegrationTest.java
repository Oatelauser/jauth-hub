package io.github.oatelauser.jauthhub;

import static io.github.oatelauser.jauthhub.AccountLifecycle.DeletionState.COMPLETED;
import static io.github.oatelauser.jauthhub.AccountLifecycle.DeletionState.NONE;
import static io.github.oatelauser.jauthhub.AccountLifecycle.DeletionState.PROCESSING;
import static io.github.oatelauser.jauthhub.AccountLifecycle.DeletionState.REQUESTED;
import static io.github.oatelauser.jauthhub.AccountLifecycle.Outcome.APPLIED;
import static io.github.oatelauser.jauthhub.AccountLifecycle.Outcome.FORBIDDEN;
import static io.github.oatelauser.jauthhub.AccountLifecycle.Outcome.INVALID_RECIPIENT;
import static io.github.oatelauser.jauthhub.AccountLifecycle.Outcome.INVALID_STATE;
import static io.github.oatelauser.jauthhub.AccountLifecycle.Outcome.OWNED_APPLICATIONS_REMAIN;
import static io.github.oatelauser.jauthhub.AccountLifecycle.Outcome.UNCHANGED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

class AccountLifecycleIntegrationTest {

    private static final String USERNAME = "lifecycle-member";
    private static final String ADMIN_NAME = "lifecycle-administrator";
    private static final String RECIPIENT_NAME = "lifecycle-recipient";
    private static final String TRANSFER_NAME = "Transfer application";
    private static final String DISPOSE_NAME = "Dispose application";
    private static final String AUTHORIZATION_COUNT =
            "select count(*) from oauth2_authorization where principal_name = ?";
    private static final String OWNERSHIP = "select owner_id from jauth_oauth_client where id = ?";
    private static final int APP_QUOTA = 20;
    private static final int BCRYPT_TEST_COST = 10;
    private static final long TIMEOUT_SECONDS = 10;
    private static final String POSTGRES_URL = "JAUTH_TEST_POSTGRES_URL";

    private final String adminId = UUID.randomUUID().toString();
    private final String memberId = UUID.randomUUID().toString();
    private final String recipientId = UUID.randomUUID().toString();
    private final String transferId = UUID.randomUUID().toString();
    private final String disposeId = UUID.randomUUID().toString();
    private final DriverManagerDataSource h2 =
            new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");

    @TempDir
    Path directory;

    @Test
    void upgradedH2PreservesProfilesUntilApprovedDeletionAndRetiresTheOldId() {
        flyway(h2, "h2").target("11").load().migrate();
        seedWorkflow(new JdbcTemplate(h2));
        flyway(h2, "h2").load().migrate();
        assertDeletionWorkflow(h2);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = POSTGRES_URL, matches = "jdbc:postgresql:.*")
    void postgresTransfersAndDisposesApplicationsBeforePurgingAccount() {
        withPostgres(source -> {
            seedWorkflow(new JdbcTemplate(source));
            assertDeletionWorkflow(source);
        });
    }

    @Test
    void disableKeepsProfileAndMfaButReenableCannotRestoreTheOldProof() {
        flyway(h2, "h2").load().migrate();
        try (var node = node(h2)) {
            var jdbc = node.getBean(JdbcTemplate.class);
            var service = node.getBean(AccountLifecycle.class);
            seedWorkflow(jdbc);
            var ordinary = authentication(memberId, false, 0);
            var admin = authentication(adminId, true, 0);
            assertThat(service.lookup(ordinary, USERNAME)).isEmpty();
            assertThat(service.setEnabled(ordinary, memberId, false)).isEqualTo(FORBIDDEN);
            assertThat(service.setEnabled(admin, memberId, false)).isEqualTo(APPLIED);
            assertThat(service.setEnabled(admin, memberId, false)).isEqualTo(UNCHANGED);
            var disabled = service.detail(admin, memberId).orElseThrow().account();
            assertThat(disabled.enabled()).isFalse();
            assertThat(disabled.username()).isEqualTo(USERNAME);
            assertThat(disabled.localPassword()).isTrue();
            assertThat(disabled.mfaEnrolled()).isTrue();
            assertThat(jdbc.queryForObject(AUTHORIZATION_COUNT, Integer.class, memberId))
                    .isZero();

            assertThat(service.setEnabled(admin, memberId, true)).isEqualTo(APPLIED);
            assertThat(service.requestDeletion(ordinary)).isEqualTo(FORBIDDEN);
            assertThat(service.requestDeletion(authentication(memberId, false, 1)))
                    .isEqualTo(APPLIED);
            assertThat(jdbc.queryForObject(AUTHORIZATION_COUNT, Integer.class, memberId))
                    .isZero();
        }
    }

    @Test
    void h2CrossedAdministratorRequestsKeepOneActiveAdmin() {
        flyway(h2, "h2").load().migrate();
        assertActiveAdministratorRemains(h2);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = POSTGRES_URL, matches = "jdbc:postgresql:.*")
    void postgresNodesCannotDisableAllActiveAdministrators() {
        withPostgres(this::assertActiveAdministratorRemains);
    }

    @Test
    void h2ProvisioningRespectsContactPolicyAndRetiresDeletedRequests() {
        flyway(h2, "h2").load().migrate();
        assertProvisioningLifecycle(h2);
    }

    @Test
    void removingLastUpstreamLinkRequiresCurrentHostPasswordProof() {
        flyway(h2, "h2").load().migrate();
        try (var node = node(h2)) {
            var jdbc = node.getBean(JdbcTemplate.class);
            String hostId = "host-member";
            String provider = "github";
            String password = UUID.randomUUID().toString();
            var hostRevision = new AtomicLong(1);
            var verifierAvailable = new AtomicBoolean(true);
            seedHostLinkedIdentity(jdbc, hostId, provider, hostRevision.get());

            var sources = new StaticListableBeanFactory();
            HostAccountStateSource state =
                    id -> Optional.of(new HostAccountStateSource.State(true, hostRevision.get()));
            HostAccountPasswordVerifier verifier = (id, supplied) -> {
                if (!verifierAvailable.get()) {
                    throw new IllegalStateException("Fixture host verifier unavailable");
                }
                return hostId.equals(id) && password.equals(supplied)
                        ? OptionalLong.of(hostRevision.get())
                        : OptionalLong.empty();
            };
            sources.addBean("hostAccountStateSource", state);
            sources.addBean("hostAccountPasswordVerifier", verifier);
            var transactionManager = node.getBean(PlatformTransactionManager.class);
            var transactions = new TransactionTemplate(transactionManager);
            var revocation = new AccountAccessRevocation(jdbc);
            var authority = new HostAccountAuthority(
                    jdbc, transactionManager, revocation, sources.getBeanProvider(HostAccountStateSource.class));
            var proof = new HostAccountPasswordProof(
                    jdbc,
                    new JdbcAccountDirectory(jdbc, authority),
                    sources.getBeanProvider(HostAccountPasswordVerifier.class));
            var unlink = new AccountIdentityUnlink(
                    jdbc, mock(UpstreamCatalog.class), revocation, node.getBean(SecurityAudit.class), proof);
            var originalSession = authentication(memberId, false, 0);
            assertThat(removeLink(transactions, unlink, originalSession, provider, null))
                    .isEqualTo(AccountIdentityUnlink.Outcome.HOST_PASSWORD_REQUIRED);
            assertThat(removeLink(transactions, unlink, originalSession, provider, "wrong-password"))
                    .isEqualTo(AccountIdentityUnlink.Outcome.HOST_PASSWORD_REQUIRED);
            verifierAvailable.set(false);
            assertThat(removeLink(transactions, unlink, originalSession, provider, password))
                    .isEqualTo(AccountIdentityUnlink.Outcome.HOST_PASSWORD_REQUIRED);
            verifierAvailable.set(true);
            hostRevision.incrementAndGet();
            assertThat(removeLink(transactions, unlink, originalSession, provider, password))
                    .isEqualTo(AccountIdentityUnlink.Outcome.INVALID);

            String linkedProviders = "select provider_id from jauth_upstream_identity where local_account_id = ?";
            assertThat(jdbc.queryForList(linkedProviders, String.class, memberId))
                    .containsExactly(provider);
            seedClient(jdbc, transferId, TRANSFER_NAME);
            seedGrant(jdbc, transferId, memberId);
            var renewedSession = authentication(memberId, false, 1);
            assertThat(removeLink(transactions, unlink, renewedSession, provider, password))
                    .isEqualTo(AccountIdentityUnlink.Outcome.REMOVED);
            assertThat(jdbc.queryForList(linkedProviders, String.class, memberId))
                    .isEmpty();
            assertThat(jdbc.queryForObject(AUTHORIZATION_COUNT, Integer.class, memberId))
                    .isZero();
            assertThat(jdbc.queryForObject(
                            "select security_version from jauth_local_account where id = ?", Long.class, memberId))
                    .isEqualTo(2L);
        }
    }

    private static AccountIdentityUnlink.Outcome removeLink(
            TransactionTemplate transactions,
            AccountIdentityUnlink unlink,
            Authentication session,
            String provider,
            String password) {
        return transactions.execute(status -> unlink.remove(session, provider, password));
    }

    private void seedHostLinkedIdentity(JdbcTemplate jdbc, String hostId, String provider, long hostRevision) {
        jdbc.update("""
                insert into jauth_local_account (id, username, enabled, host_password_managed) values (?, ?, true, true)
                """, memberId, USERNAME);
        jdbc.update("""
                insert into jauth_host_account (local_account_id, host_account_id, host_revision, host_enabled)
                values (?, ?, ?, true)
                """, memberId, hostId, hostRevision);
        jdbc.update("""
                insert into jauth_upstream_identity (provider_id, issuer, subject, local_account_id)
                values (?, 'https://github.com', 'host-linked-subject', ?)
                """, provider, memberId);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = POSTGRES_URL, matches = "jdbc:postgresql:.*")
    void postgresProvisioningRespectsContactPolicyAndRetiresDeletedRequests() {
        withPostgres(this::assertProvisioningLifecycle);
    }

    private void assertProvisioningLifecycle(DriverManagerDataSource source) {
        try (var node = node(source)) {
            var jdbc = node.getBean(JdbcTemplate.class);
            var lifecycle = node.getBean(AccountLifecycle.class);
            var provisioning = hostProvisioning(node);
            seedAccount(jdbc, adminId, ADMIN_NAME, true, false);
            var admin = authentication(adminId, true, 0);
            UUID requestId = UUID.randomUUID();
            String hostId = "fixture-provisioned-account";
            String password = UUID.randomUUID().toString();

            assertThatThrownBy(() -> provisioning.provision(requestId, hostId, USERNAME, password, null))
                    .isInstanceOf(IllegalArgumentException.class);
            String subject = provisioning.provision(requestId, hostId, USERNAME, password, "Member@Example.ORG");
            assertThat(lifecycle.detail(admin, subject).orElseThrow().account().verifiedEmail())
                    .isEqualTo("member@example.org");
            assertThatThrownBy(() -> provisioning.provision(
                            UUID.randomUUID(),
                            "unbound-fixture-account",
                            RECIPIENT_NAME,
                            password,
                            "MEMBER@example.org"))
                    .isInstanceOf(IllegalStateException.class);

            assertThat(lifecycle.requestDeletion(authentication(subject, false, 0)))
                    .isEqualTo(APPLIED);
            assertThat(lifecycle.beginDeletion(admin, subject)).isEqualTo(APPLIED);
            assertThatThrownBy(
                            () -> provisioning.provision(requestId, hostId, USERNAME, password, "member@example.org"))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(lifecycle.completeDeletion(admin, subject)).isEqualTo(APPLIED);
            assertThatThrownBy(
                            () -> provisioning.provision(requestId, hostId, USERNAME, password, "member@example.org"))
                    .isInstanceOf(IllegalStateException.class);

            assertThat(lifecycle.lookup(admin, USERNAME)).isEmpty();
            assertThat(lifecycle.detail(admin, subject).orElseThrow().account().deletionState())
                    .isEqualTo(COMPLETED);
            assertThat(jdbc.queryForList("select host_account_id from jauth_host_account", String.class))
                    .isEmpty();
            assertThat(jdbc.queryForList("""
                    select target_account_id from jauth_security_audit where event_type = 'account.host_provisioned'
                    """, String.class)).containsExactly(subject);
        }
    }

    private static HostAccountProvisioning hostProvisioning(AnnotationConfigApplicationContext node) {
        var sources = new StaticListableBeanFactory();
        HostAccountStateSource source = hostId -> Optional.of(new HostAccountStateSource.State(true, 1));
        sources.addBean("hostAccountStateSource", source);
        var jdbc = node.getBean(JdbcTemplate.class);
        var transactions = node.getBean(PlatformTransactionManager.class);
        var hostAccounts = new HostAccountAuthority(
                jdbc,
                transactions,
                new AccountAccessRevocation(jdbc),
                sources.getBeanProvider(HostAccountStateSource.class));
        return new HostAccountProvisioning(
                jdbc,
                transactions,
                hostAccounts,
                new BCryptPasswordEncoder(BCRYPT_TEST_COST),
                node.getBean(SecurityAudit.class),
                sources.getBeanProvider(HostAccountPasswordVerifier.class),
                "verified-email");
    }

    private void assertDeletionWorkflow(DriverManagerDataSource source) {
        try (var node = node(source)) {
            var jdbc = node.getBean(JdbcTemplate.class);
            var service = node.getBean(AccountLifecycle.class);
            var admin = authentication(adminId, true, 0);
            var member = authentication(memberId, false, 0);
            assertThat(service.lookup(admin, "LIFECYCLE-MEMBER"))
                    .extracting(AccountLifecycle.AccountView::id)
                    .containsExactly(memberId);
            assertThat(service.lookup(admin, "")).hasSize(3);
            assertThat(service.deletionStatus(member)).get().isEqualTo(new AccountLifecycle.DeletionView(NONE, null));
            assertThat(service.beginDeletion(admin, memberId)).isEqualTo(INVALID_STATE);
            assertThat(service.requestDeletion(member)).isEqualTo(APPLIED);
            assertThat(service.requestDeletion(member)).isEqualTo(UNCHANGED);
            var requested = service.detail(admin, memberId).orElseThrow();
            assertThat(requested.account().deletionState()).isEqualTo(REQUESTED);
            assertThat(requested.account().enabled()).isTrue();
            assertThat(service.deletionStatus(member))
                    .get()
                    .isEqualTo(new AccountLifecycle.DeletionView(
                            REQUESTED, requested.account().deletionRequestedAt()));
            assertThat(service.lookup(admin, "", REQUESTED)).containsExactly(requested.account());
            assertThat(service.lookup(admin, "").getFirst()).isEqualTo(requested.account());
            assertThat(requested.applications())
                    .extracting(AccountLifecycle.OwnedApplication::id)
                    .containsExactlyInAnyOrder(transferId, disposeId);
            assertThat(jdbc.queryForObject(AUTHORIZATION_COUNT, Integer.class, memberId))
                    .isEqualTo(1);
            assertThat(service.disposeApplication(admin, memberId, disposeId)).isEqualTo(INVALID_STATE);

            assertThat(service.beginDeletion(admin, memberId)).isEqualTo(APPLIED);
            var processing = service.detail(admin, memberId).orElseThrow().account();
            assertThat(processing.deletionState()).isEqualTo(PROCESSING);
            assertThat(processing.enabled()).isFalse();
            assertThat(service.lookup(admin, "", PROCESSING)).containsExactly(processing);
            assertThat(service.lookup(admin, "", REQUESTED)).isEmpty();
            assertThat(service.deletionStatus(member)).isEmpty();
            assertThat(jdbc.queryForObject(AUTHORIZATION_COUNT, Integer.class, memberId))
                    .isZero();
            assertThat(service.setEnabled(admin, memberId, true)).isEqualTo(INVALID_STATE);
            assertThat(service.completeDeletion(admin, memberId)).isEqualTo(OWNED_APPLICATIONS_REMAIN);
            assertThat(service.transferApplication(admin, memberId, transferId, memberId))
                    .isEqualTo(INVALID_RECIPIENT);

            assertThat(service.transferApplication(admin, memberId, transferId, recipientId))
                    .isEqualTo(APPLIED);
            assertTransferred(jdbc);
            assertThat(service.disposeApplication(admin, memberId, disposeId)).isEqualTo(APPLIED);
            assertDisposed(jdbc);
            assertThat(service.completeDeletion(admin, memberId)).isEqualTo(APPLIED);
            assertThat(service.completeDeletion(admin, memberId)).isEqualTo(UNCHANGED);
            assertTombstone(jdbc, service, admin);
            assertThat(node.getBean(DeveloperAccess.class).setDeveloper(adminId, memberId, true))
                    .isFalse();
            assertRecipientCanResume(node);
        }
    }

    private void assertTransferred(JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject(OWNERSHIP, String.class, transferId)).isEqualTo(recipientId);
        assertThat(jdbc.queryForObject(
                        "select enabled from jauth_oauth_client where id = ?", Boolean.class, transferId))
                .isFalse();
        assertThat(jdbc.queryForObject("""
                select count(*) from jauth_oauth_client_credential where client_id = ?
                """, Integer.class, transferId)).isZero();
        assertThat(jdbc.queryForObject("""
                select count(*) from jauth_oauth_redirect where client_id = ?
                """, Integer.class, transferId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                select count(*) from oauth2_authorization where registered_client_id = ?
                """, Integer.class, transferId)).isZero();
        assertThat(jdbc.queryForObject("""
                select count(*) from oauth2_authorization_consent where registered_client_id = ?
                """, Integer.class, transferId)).isEqualTo(2);
    }

    private void assertDisposed(JdbcTemplate jdbc) {
        assertThat(jdbc.queryForList(OWNERSHIP, String.class, disposeId)).isEmpty();
        assertThat(jdbc.queryForObject("""
                select count(*) from oauth2_authorization_consent where registered_client_id = ?
                """, Integer.class, disposeId)).isZero();
        assertThat(jdbc.queryForObject("""
                select count(*) from jauth_oauth_client_credential where client_id = ?
                """, Integer.class, disposeId)).isZero();
    }

    private void assertRecipientCanResume(AnnotationConfigApplicationContext node) {
        var applications = node.getBean(ManagedApplicationActions.class);
        var replacement = applications.replace(recipientId, transferId);
        assertThat(replacement.secret().value()).isNotBlank();
        assertThat(replacement.client().enabled()).isFalse();
        assertThat(applications.setEnabled(recipientId, transferId, true).enabled())
                .isTrue();
        assertThat(node.getBean(ManagedClientStore.class).activeCredentialHashes(transferId))
                .hasSize(1);
    }

    private void assertTombstone(JdbcTemplate jdbc, AccountLifecycle service, Authentication admin) {
        var deleted = service.detail(admin, memberId).orElseThrow();
        assertThat(deleted.account().deletionState()).isEqualTo(COMPLETED);
        assertThat(deleted.account().username()).isNull();
        assertThat(deleted.account().verifiedEmail()).isNull();
        assertThat(deleted.account().localPassword()).isFalse();
        assertThat(deleted.account().mfaEnrolled()).isFalse();
        assertThat(deleted.applications()).isEmpty();
        assertThat(service.lookup(admin, USERNAME)).isEmpty();
        assertThat(service.lookup(admin, "", COMPLETED)).containsExactly(deleted.account());
        assertThat(service.lookup(admin, memberId))
                .extracting(AccountLifecycle.AccountView::id)
                .containsExactly(memberId);
        assertThat(service.setEnabled(admin, memberId, true)).isEqualTo(INVALID_STATE);
        assertThat(jdbc.queryForObject("""
                select count(*) from jauth_upstream_identity where local_account_id = ?
                """, Integer.class, memberId)).isZero();
        assertThat(jdbc.queryForObject("""
                select count(*) from spring_session where principal_name = ?
                """, Integer.class, memberId)).isZero();
        assertThat(jdbc.queryForObject("""
                select count(*) from oauth2_authorization_consent where principal_name = ?
                """, Integer.class, memberId)).isZero();
        assertThatThrownBy(() -> seedAccount(jdbc, memberId, "reused-id", false, false))
                .isInstanceOf(DuplicateKeyException.class);
        seedAccount(jdbc, UUID.randomUUID().toString(), USERNAME, false, false);
    }

    private void assertActiveAdministratorRemains(DriverManagerDataSource source) {
        try (var first = node(source);
                var second = node(source)) {
            var jdbc = first.getBean(JdbcTemplate.class);
            seedAccount(jdbc, adminId, ADMIN_NAME, true, true);
            seedAccount(jdbc, recipientId, RECIPIENT_NAME, true, true);
            var a = authentication(adminId, true, 0);
            var b = authentication(recipientId, true, 0);
            var serviceA = first.getBean(AccountLifecycle.class);
            var serviceB = second.getBean(AccountLifecycle.class);
            var start = new CyclicBarrier(2);
            var left = disable(start, serviceA, a, recipientId);
            var right = disable(start, serviceB, b, adminId);
            assertThat(List.of(
                            left.orTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS).join(),
                            right.orTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS).join()))
                    .containsExactlyInAnyOrder(APPLIED, FORBIDDEN);
            var active = jdbc.queryForList(
                    "select id from jauth_local_account where is_admin = true and enabled = true", String.class);
            assertThat(active).hasSize(1);
            String remaining = active.getFirst();
            var admin = authentication(remaining, true, 0);
            assertThat(serviceA.setEnabled(admin, remaining, false)).isEqualTo(FORBIDDEN);
            assertThat(serviceA.requestDeletion(admin)).isEqualTo(APPLIED);
            assertThat(serviceA.beginDeletion(admin, remaining)).isEqualTo(FORBIDDEN);
        }
    }

    private static CompletableFuture<AccountLifecycle.Outcome> disable(
            CyclicBarrier barrier, AccountLifecycle service, Authentication actor, String target) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                barrier.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Fixture interrupted", exception);
            } catch (BrokenBarrierException | TimeoutException exception) {
                throw new IllegalStateException("Fixture barrier failed", exception);
            }
            return service.setEnabled(actor, target, false);
        });
    }

    private void seedWorkflow(JdbcTemplate jdbc) {
        seedAccount(jdbc, memberId, USERNAME, false, true);
        seedAccount(jdbc, adminId, ADMIN_NAME, true, true);
        seedAccount(jdbc, recipientId, RECIPIENT_NAME, false, true);
        jdbc.update("""
                insert into jauth_upstream_identity (provider_id, issuer, subject, local_account_id)
                values ('local-fixture', 'https://id.example.org', 'fixture-subject', ?)
                """, memberId);
        jdbc.update("""
                insert into jauth_mfa_credential (account_id, encrypted_secret, last_accepted_step)
                values (?, 'sealed-fixture', 0)
                """, memberId);
        String sessionId = UUID.randomUUID().toString();
        jdbc.update("""
                insert into spring_session (primary_id, session_id, creation_time, last_access_time,
                    max_inactive_interval, expiry_time, principal_name)
                values (?, ?, 0, 0, 1, 1, ?)
                """, sessionId, sessionId, memberId);
        seedClient(jdbc, transferId, TRANSFER_NAME);
        seedClient(jdbc, disposeId, DISPOSE_NAME);
        seedGrant(jdbc, transferId, memberId);
        seedGrant(jdbc, transferId, recipientId);
        seedGrant(jdbc, disposeId, recipientId);
    }

    private static void seedAccount(JdbcTemplate jdbc, String id, String name, boolean admin, boolean developer) {
        jdbc.update("""
                insert into jauth_local_account (id, username, verified_email, password_hash, enabled, is_admin, is_developer)
                values (?, ?, ?, ?, true, ?, ?)
                """, id, name, name + "@example.org", UUID.randomUUID().toString(), admin, developer);
    }

    private void seedClient(JdbcTemplate jdbc, String id, String name) {
        jdbc.update("""
                insert into jauth_oauth_client (id, client_id, client_name, owner_id, client_kind, resource_id)
                values (?, ?, ?, ?, 'CONFIDENTIAL', 'userinfo')
                """, id, "app_" + id, name, memberId);
        jdbc.update("""
                insert into jauth_oauth_client_credential (client_id, slot, secret_hash, issued_at)
                values (?, 'current', ?, current_timestamp)
                """, id, UUID.randomUUID().toString());
        jdbc.update("""
                insert into jauth_oauth_redirect (client_id, redirect_uri, browser_origin)
                values (?, 'https://app.example.org/callback', 'https://app.example.org')
                """, id);
    }

    private static void seedGrant(JdbcTemplate jdbc, String app, String owner) {
        jdbc.update("""
                insert into oauth2_authorization (id, registered_client_id, principal_name, authorization_grant_type)
                values (?, ?, ?, 'authorization_code')
                """, UUID.randomUUID().toString(), app, owner);
        jdbc.update("""
                insert into oauth2_authorization_consent (registered_client_id, principal_name, authorities)
                values (?, ?, 'SCOPE_openid')
                """, app, owner);
    }

    private AnnotationConfigApplicationContext node(DriverManagerDataSource source) {
        var context = new AnnotationConfigApplicationContext();
        context.register(TransactionConfiguration.class);
        context.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(source));
        context.registerBean(PlatformTransactionManager.class, () -> new JdbcTransactionManager(source));
        context.registerBean(
                DeveloperAccess.class, () -> new DeveloperAccess(context.getBean(JdbcTemplate.class), false));
        context.registerBean(ManagedClientStore.class, () -> clients(context));
        context.registerBean(SecurityAudit.class, () -> new SecurityAudit(context.getBean(JdbcTemplate.class), 180));
        context.registerBean(ManagedApplicationActions.class);
        context.registerBean(
                AccountLifecycle.class,
                () -> new AccountLifecycle(
                        new AccountLifecycleStore(
                                context.getBean(JdbcTemplate.class),
                                new AccountAccessRevocation(context.getBean(JdbcTemplate.class)),
                                context.getBean(SecurityAudit.class)),
                        context.getBean(DeveloperAccess.class),
                        context.getBean(ManagedClientStore.class)));
        context.refresh();
        return context;
    }

    private ManagedClientStore clients(AnnotationConfigApplicationContext context) {
        var jdbc = context.getBean(JdbcTemplate.class);
        var access = context.getBean(DeveloperAccess.class);
        var properties = new AuthServerProperties(URI.create("http://localhost:5173"), directory, "");
        var credentials = new ManagedClientCredentials(jdbc, new BCryptPasswordEncoder(BCRYPT_TEST_COST), "24h");
        var catalog = new ResourceScopeCatalog(jdbc, access, credentials);
        return new ManagedClientStore(jdbc, access, catalog, credentials, !properties.usesHttps(), APP_QUOTA);
    }

    private static FluentConfiguration flyway(DriverManagerDataSource source, String kind) {
        return Flyway.configure().dataSource(source).locations("classpath:jauth/db/migration/" + kind);
    }

    private static void withPostgres(Consumer<DriverManagerDataSource> scenario) {
        String base = System.getenv(POSTGRES_URL);
        String separator = base.contains("?") ? "&" : "?";
        String schema = "jauth_lifecycle_" + UUID.randomUUID().toString().replace("-", "");
        var source = new DriverManagerDataSource(
                base + separator + "currentSchema=" + schema,
                System.getenv("JAUTH_TEST_POSTGRES_USERNAME"),
                System.getenv("JAUTH_TEST_POSTGRES_PASSWORD"));
        var database = flyway(source, "postgresql")
                .schemas(schema)
                .cleanDisabled(false)
                .load();
        try {
            database.migrate();
            scenario.accept(source);
        } finally {
            database.clean();
        }
    }

    private static Authentication authentication(String id, boolean admin, long version) {
        var token = UsernamePasswordAuthenticationToken.authenticated(
                id, null, AuthorityUtils.createAuthorityList(admin ? "ROLE_ADMIN" : "ROLE_USER"));
        token.setDetails(Map.of("securityVersion", Long.toString(version)));
        return token;
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class TransactionConfiguration {}
}
