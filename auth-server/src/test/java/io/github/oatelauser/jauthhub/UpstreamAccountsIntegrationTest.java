package io.github.oatelauser.jauthhub;

import static io.github.oatelauser.jauthhub.HostAccountTestSupport.localAuthority;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

class UpstreamAccountsIntegrationTest {

    private static final String GOOGLE_ISSUER = "https://accounts.google.com";
    private static final String GITHUB_ISSUER = "https://github.com";
    private static final boolean MAIL_REQUIRED = true;
    private static final boolean NO_MAIL = false;
    private static final long DEPLOYED_PROVIDER = 0L;
    private static final long INITIAL_ACCOUNT_VERSION = 0L;
    private static final long CONCURRENCY_TIMEOUT_SECONDS = 10L;

    @Test
    void closingSignupBeforeFinalWriteStopsImmediateAndVerifiedPaths() {
        try (var context = database(true, MAIL_REQUIRED, false)) {
            var accounts = context.getBean(UpstreamAccounts.class);
            var policy = context.getBean(SignupPolicy.class);
            var identity = github("5001");
            assertThat(accounts.signupStatus(identity))
                    .isEqualTo(UpstreamAccounts.SignupStatus.VERIFIED_EMAIL_REQUIRED);
            when(policy.lockEnabled(SignupPolicy.Kind.EXTERNAL)).thenReturn(false);
            assertThatThrownBy(() -> accounts.create(identity, "member", DEPLOYED_PROVIDER))
                    .isInstanceOfSatisfying(
                            UpstreamAccounts.AccountException.class,
                            failure -> assertThat(failure.reason()).isEqualTo(UpstreamAccounts.Reason.SIGNUP_CLOSED));
            assertThatThrownBy(
                            () -> accounts.createVerified(identity, "member", "member@example.test", DEPLOYED_PROVIDER))
                    .isInstanceOfSatisfying(
                            UpstreamAccounts.AccountException.class,
                            failure -> assertThat(failure.reason()).isEqualTo(UpstreamAccounts.Reason.SIGNUP_CLOSED));
            assertThat(accounts.findLocalAccount(identity)).isEmpty();
        }
    }

    @Test
    void closedSignupStillAllowsExplicitLinkAndDeniesDisabledAccount() {
        try (var context = database(false, MAIL_REQUIRED, false)) {
            var service = context.getBean(UpstreamAccounts.class);
            var jdbc = context.getBean(JdbcTemplate.class);
            var encoder = context.getBean(PasswordEncoder.class);
            String password = UUID.randomUUID().toString();
            String accountId = UUID.randomUUID().toString();
            jdbc.update(
                    "insert into jauth_local_account (id, username, enabled, password_hash) values (?, ?, true, ?)",
                    accountId,
                    "existing",
                    encoder.encode(password));
            var identity = github("101");

            assertThat(service.signupStatus(identity)).isEqualTo(UpstreamAccounts.SignupStatus.CLOSED);
            assertThat(service.findLocalAccount(identity).map(AccountDirectory.Account::id))
                    .isEmpty();
            assertThatThrownBy(() -> service.create(identity, "automatic", DEPLOYED_PROVIDER))
                    .isInstanceOfSatisfying(
                            UpstreamAccounts.AccountException.class,
                            failure -> assertThat(failure.reason()).isEqualTo(UpstreamAccounts.Reason.SIGNUP_CLOSED));
            assertThat(service.canConfirmWithPassword(accountId)).isTrue();
            assertThat(service.passwordMatches(accountId, password)).isTrue();
            assertThat(service.passwordMatches(accountId, password + "-wrong")).isFalse();
            assertThat(service.passwordMatches(accountId, "语".repeat(25))).isFalse();
            service.bind(accountId, identity, DEPLOYED_PROVIDER, INITIAL_ACCOUNT_VERSION);
            service.bind(accountId, identity, DEPLOYED_PROVIDER, INITIAL_ACCOUNT_VERSION);

            assertThat(service.findLocalAccount(identity).map(AccountDirectory.Account::id))
                    .contains(accountId);
            assertThat(service.boundProviders(accountId)).containsExactly("github");
            assertThatThrownBy(() -> service.bind(accountId, github("102"), DEPLOYED_PROVIDER, INITIAL_ACCOUNT_VERSION))
                    .isInstanceOfSatisfying(
                            UpstreamAccounts.AccountException.class,
                            failure -> assertThat(failure.reason()).isEqualTo(UpstreamAccounts.Reason.CONFLICT));

            jdbc.update("update jauth_local_account set enabled = false where id = ?", accountId);
            assertThat(service.canConfirmWithPassword(accountId)).isFalse();
            assertThatThrownBy(() -> service.findLocalAccount(identity).map(AccountDirectory.Account::id))
                    .isInstanceOfSatisfying(
                            UpstreamAccounts.AccountException.class,
                            failure ->
                                    assertThat(failure.reason()).isEqualTo(UpstreamAccounts.Reason.ACCOUNT_DISABLED));
        }
    }

    @Test
    void localPasswordProofRemainsRequiredWhenHostStateIsUnavailable() {
        String hostAccountId = "local-password-owner";
        var source = mock(HostAccountStateSource.class);
        when(source.lookup(hostAccountId))
                .thenReturn(Optional.of(new HostAccountStateSource.State(true, INITIAL_ACCOUNT_VERSION)));
        try (var context = database(false, NO_MAIL, false, source)) {
            var service = context.getBean(UpstreamAccounts.class);
            var jdbc = context.getBean(JdbcTemplate.class);
            var encoder = context.getBean(PasswordEncoder.class);
            String accountId = UUID.randomUUID().toString();
            String password = UUID.randomUUID().toString();
            jdbc.update(
                    "insert into jauth_local_account (id, username, enabled, password_hash) values (?, ?, true, ?)",
                    accountId,
                    "linked-local-account",
                    encoder.encode(password));
            jdbc.update("""
                    insert into jauth_host_account (local_account_id, host_account_id, host_revision, host_enabled)
                    values (?, ?, ?, true)
                    """, accountId, hostAccountId, INITIAL_ACCOUNT_VERSION);

            assertThat(service.passwordMatches(accountId, password)).isTrue();
            when(source.lookup(hostAccountId)).thenThrow(new IllegalStateException("Fixture host state unavailable"));

            assertThat(service.hasLocalPassword(accountId)).isTrue();
            assertThat(service.canConfirmWithPassword(accountId)).isTrue();
            assertThat(service.passwordMatches(accountId, password)).isFalse();
        }
    }

    @Test
    void noMailCreatesAnUpstreamOnlyAccountAndMatchesTheEntireIdentity() {
        try (var context = database(true, NO_MAIL, false)) {
            var service = context.getBean(UpstreamAccounts.class);
            var jdbc = context.getBean(JdbcTemplate.class);
            var identity = github("301");
            String accountId =
                    service.create(identity, "upstream-only", DEPLOYED_PROVIDER).id();

            assertThat(service.findLocalAccount(identity).map(AccountDirectory.Account::id))
                    .contains(accountId);
            assertThat(service.findLocalAccount(google("301", null)).map(AccountDirectory.Account::id))
                    .isEmpty();
            assertThat(service.findLocalAccount(new UpstreamIdentity("github", "https://other.example", "301", null))
                            .map(AccountDirectory.Account::id))
                    .isEmpty();
            assertThat(service.canConfirmWithPassword(accountId)).isFalse();
            assertThatThrownBy(() -> new LocalAccountServiceImpl(new JdbcAccountDirectory(jdbc, localAuthority(jdbc)))
                            .loadUserByUsername("upstream-only"))
                    .isInstanceOf(UsernameNotFoundException.class);
            assertThat(jdbc.queryForObject(
                            "select verified_email from jauth_local_account where id = ?", String.class, accountId))
                    .isNull();
        }
    }

    @Test
    void verifiedEmailPolicyOnlyAcceptsOptedInGoogleVerification() {
        var claimed = google("701", "Account.Owner@Example.ORG");
        try (var context = database(true, MAIL_REQUIRED, false)) {
            var service = context.getBean(UpstreamAccounts.class);
            assertThat(service.signupStatus(claimed)).isEqualTo(UpstreamAccounts.SignupStatus.VERIFIED_EMAIL_REQUIRED);
        }
        try (var context = database(true, MAIL_REQUIRED, true)) {
            var service = context.getBean(UpstreamAccounts.class);
            assertThat(service.trustedVerifiedEmail(claimed)).contains("account.owner@example.org");
            assertThat(service.signupStatus(claimed)).isEqualTo(UpstreamAccounts.SignupStatus.ALLOWED);
            assertThat(service.signupStatus(github("701")))
                    .isEqualTo(UpstreamAccounts.SignupStatus.VERIFIED_EMAIL_REQUIRED);
            assertThat(service.signupStatus(
                            new UpstreamIdentity("google", "https://other.example", "701", claimed.verifiedEmail())))
                    .isEqualTo(UpstreamAccounts.SignupStatus.VERIFIED_EMAIL_REQUIRED);
            assertThat(service.signupStatus(google("701", "not-an-email")))
                    .isEqualTo(UpstreamAccounts.SignupStatus.VERIFIED_EMAIL_REQUIRED);
            assertThat(service.signupStatus(google("701", "owner@-example.org")))
                    .isEqualTo(UpstreamAccounts.SignupStatus.VERIFIED_EMAIL_REQUIRED);
            assertThat(service.signupStatus(google("701", "owner@example.org.")))
                    .isEqualTo(UpstreamAccounts.SignupStatus.VERIFIED_EMAIL_REQUIRED);
        }
    }

    @Test
    void matchingVerifiedEmailNeverGrantsAnotherIdentityAccessToTheExistingAccount() {
        try (var context = database(true, MAIL_REQUIRED, true)) {
            var service = context.getBean(UpstreamAccounts.class);
            var jdbc = context.getBean(JdbcTemplate.class);
            var original = google("801", "owner@example.org");
            var conflict = google("802", "OWNER@example.ORG");
            String accountId =
                    service.create(original, "owner", DEPLOYED_PROVIDER).id();

            assertThat(service.findLocalAccount(conflict).map(AccountDirectory.Account::id))
                    .isEmpty();
            assertThatThrownBy(() -> service.create(conflict, "new-owner", DEPLOYED_PROVIDER))
                    .isInstanceOfSatisfying(
                            UpstreamAccounts.AccountException.class,
                            failure -> assertThat(failure.reason()).isEqualTo(UpstreamAccounts.Reason.CONFLICT));
            assertThat(service.findLocalAccount(original).map(AccountDirectory.Account::id))
                    .contains(accountId);
            assertThat(service.findLocalAccount(conflict).map(AccountDirectory.Account::id))
                    .isEmpty();
            assertThat(jdbc.queryForObject("select count(*) from jauth_local_account", Integer.class))
                    .isEqualTo(1);
        }
    }

    @Test
    void claimedVerifiedEmailRequiresBindingFromTheOwner() {
        try (var context = database(true, MAIL_REQUIRED, true)) {
            var service = context.getBean(UpstreamAccounts.class);
            var jdbc = context.getBean(JdbcTemplate.class);
            String ownerId = UUID.randomUUID().toString();
            String otherId = UUID.randomUUID().toString();
            jdbc.update(
                    "insert into jauth_local_account (id, username, enabled, verified_email) values (?, ?, true, ?)",
                    ownerId,
                    "email-owner",
                    "owner@example.org");
            jdbc.update(
                    "insert into jauth_local_account (id, username, enabled) values (?, ?, true)",
                    otherId,
                    "other-account");
            var claimed = google("851", "OWNER@example.org");
            var unclaimed = google("852", "unclaimed@example.org");

            assertThatThrownBy(() -> service.bind(otherId, claimed, DEPLOYED_PROVIDER, INITIAL_ACCOUNT_VERSION))
                    .isInstanceOfSatisfying(
                            UpstreamAccounts.AccountException.class,
                            failure -> assertThat(failure.reason()).isEqualTo(UpstreamAccounts.Reason.CONFLICT));
            assertThat(service.findLocalAccount(claimed).map(AccountDirectory.Account::id))
                    .isEmpty();
            service.bind(ownerId, claimed, DEPLOYED_PROVIDER, INITIAL_ACCOUNT_VERSION);
            service.bind(otherId, unclaimed, DEPLOYED_PROVIDER, INITIAL_ACCOUNT_VERSION);

            assertThat(service.findLocalAccount(claimed).map(AccountDirectory.Account::id))
                    .contains(ownerId);
            assertThat(service.findLocalAccount(unclaimed).map(AccountDirectory.Account::id))
                    .contains(otherId);
            assertThat(jdbc.queryForObject(
                            "select verified_email from jauth_local_account where id = ?", String.class, otherId))
                    .isNull();
        }
    }

    @Test
    void simultaneousSignupAttemptsLeaveJustOneBoundAccount() throws Exception {
        try (var context = database(true, NO_MAIL, false)) {
            var service = context.getBean(UpstreamAccounts.class);
            var jdbc = context.getBean(JdbcTemplate.class);
            var identity = github("401");
            var startingLine = new CyclicBarrier(2);
            var first =
                    CompletableFuture.supplyAsync(() -> attemptSignup(service, identity, "parallel-a", startingLine));
            var second =
                    CompletableFuture.supplyAsync(() -> attemptSignup(service, identity, "parallel-b", startingLine));

            assertThat(first.get(CONCURRENCY_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                    .isNotEqualTo(second.get(CONCURRENCY_TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertThat(service.findLocalAccount(identity).map(AccountDirectory.Account::id))
                    .isPresent();
            assertThat(jdbc.queryForObject("select count(*) from jauth_local_account", Integer.class))
                    .isEqualTo(1);
            assertThat(jdbc.queryForObject("select count(*) from jauth_upstream_identity", Integer.class))
                    .isEqualTo(1);
        }
    }

    private static AnnotationConfigApplicationContext database(boolean signup, boolean mail, boolean trust) {
        return database(signup, mail, trust, null);
    }

    private static AnnotationConfigApplicationContext database(
            boolean signup, boolean mail, boolean trust, HostAccountStateSource source) {
        var dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:upstream-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:jauth/db/migration/h2")
                .load()
                .migrate();
        var jdbc = new JdbcTemplate(dataSource);
        var encoder = new BCryptPasswordEncoder();
        var policy = mock(SignupPolicy.class);
        when(policy.enabled(SignupPolicy.Kind.EXTERNAL)).thenReturn(signup);
        when(policy.lockEnabled(SignupPolicy.Kind.EXTERNAL)).thenReturn(signup);
        var context = new AnnotationConfigApplicationContext();
        context.register(TransactionSupport.class);
        context.registerBean(JdbcTemplate.class, () -> jdbc);
        context.registerBean(PasswordEncoder.class, () -> encoder);
        context.registerBean(PlatformTransactionManager.class, () -> new JdbcTransactionManager(dataSource));
        context.registerBean(HostAccountAuthority.class, () -> {
            var sources = new StaticListableBeanFactory();
            if (source != null) {
                sources.addBean("hostAccountStateSource", source);
            }
            return new HostAccountAuthority(
                    jdbc,
                    context.getBean(PlatformTransactionManager.class),
                    new AccountAccessRevocation(jdbc),
                    sources.getBeanProvider(HostAccountStateSource.class));
        });
        context.registerBean(SignupPolicy.class, () -> policy);
        context.registerBean(
                UpstreamAccounts.class,
                () -> new UpstreamAccounts(
                        jdbc,
                        encoder,
                        policy,
                        context.getBean(HostAccountAuthority.class),
                        mock(HostAccountPasswordProof.class),
                        mail,
                        identity -> trust
                                && UpstreamProviderConfiguration.GOOGLE.equals(identity.providerId())
                                && GOOGLE_ISSUER.equals(identity.issuer())));
        context.refresh();
        return context;
    }

    private static boolean attemptSignup(
            UpstreamAccounts service, UpstreamIdentity identity, String username, CyclicBarrier startingLine) {
        try {
            startingLine.await(CONCURRENCY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            service.create(identity, username, DEPLOYED_PROVIDER);
            return true;
        } catch (UpstreamAccounts.AccountException ex) {
            assertThat(ex.reason()).isEqualTo(UpstreamAccounts.Reason.CONFLICT);
            return false;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        } catch (BrokenBarrierException | TimeoutException ex) {
            throw new IllegalStateException("Concurrent signup test did not start", ex);
        }
    }

    private static UpstreamIdentity github(String id) {
        return new UpstreamIdentity("github", GITHUB_ISSUER, id, null);
    }

    private static UpstreamIdentity google(String id, String verifiedEmail) {
        return new UpstreamIdentity("google", GOOGLE_ISSUER, id, verifiedEmail);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class TransactionSupport {}
}
