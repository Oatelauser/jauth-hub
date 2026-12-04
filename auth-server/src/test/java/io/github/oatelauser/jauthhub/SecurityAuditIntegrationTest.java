package io.github.oatelauser.jauthhub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class SecurityAuditIntegrationTest {

    private static final String AUTHORIZED = "app.authorized";
    private static final String REFRESHED = "token.refreshed";
    private static final String ACTOR = "account-actor";
    private static final String TARGET = "account-target";
    private static final String OTHER = "account-other";
    private static final String WORKSTATION = "2001:db8::5";
    private static final String CLIENT = "custom-client";
    private static final String PROVIDER = "oidc-company";
    private static final int RETENTION_DAYS = 180;
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");
    private static final String FIRST = "b715f385-2701-4def-94aa-000000000001";
    private static final String SECOND = "b715f385-2701-4def-94aa-000000000002";
    private static final String THIRD = "b715f385-2701-4def-94aa-000000000003";
    private static final String FOURTH = "b715f385-2701-4def-94aa-000000000004";

    private JdbcTemplate jdbc;
    private TransactionTemplate transaction;
    private SecurityAudit audit;
    private Flyway flyway;
    private boolean postgres;

    @BeforeEach
    void migrate() {
        String url = System.getenv("JAUTH_TEST_POSTGRES_URL");
        postgres = url != null && url.startsWith("jdbc:postgresql:");
        DriverManagerDataSource source = postgres ? configurePostgres(url) : configureH2();
        flyway.migrate();
        jdbc = new JdbcTemplate(source);
        transaction = new TransactionTemplate(new JdbcTransactionManager(source));
        audit = new SecurityAudit(jdbc, RETENTION_DAYS, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterEach
    void close() {
        RequestContextHolder.resetRequestAttributes();
        if (postgres) {
            flyway.clean();
        } else {
            jdbc.execute("shutdown");
        }
    }

    @Test
    void recordsOnlyDefinedIdentifiersAndRequestMetadata() {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr(WORKSTATION);
        request.addHeader("X-Forwarded-For", "198.51.100.111");
        request.addHeader("User-Agent", "curl/8.17.1 " + "a".repeat(500));
        request.addHeader("Authorization", "Bearer " + UUID.randomUUID());
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        audit.record(AUTHORIZED, ACTOR, TARGET, CLIENT, PROVIDER);
        RequestContextHolder.resetRequestAttributes();
        audit.record(REFRESHED, null, TARGET);

        var http = audit.page(AUTHORIZED, ACTOR, TARGET, null, null).entries().getFirst();
        assertThat(http.actorAccountId()).isEqualTo(ACTOR);
        assertThat(http.targetAccountId()).isEqualTo(TARGET);
        assertThat(http.registeredClientId()).isEqualTo(CLIENT);
        assertThat(http.providerId()).isEqualTo(PROVIDER);
        assertThat(http.peerIp()).isEqualTo(WORKSTATION);
        assertThat(http.userAgent()).isEqualTo("curl/8.17.1");

        var background =
                audit.page(REFRESHED, null, TARGET, null, null).entries().getFirst();
        assertThat(background.actorAccountId()).isNull();
        assertThat(background.peerIp()).isNull();
        assertThat(background.userAgent()).isNull();
    }

    @Test
    void sortsTiedEventsStablyAndFiltersByExactIdentifiers() {
        Instant tied = NOW.minusSeconds(2);
        insert(FIRST, AUTHORIZED, ACTOR, TARGET, tied.minusSeconds(1));
        insert(SECOND, AUTHORIZED, ACTOR, TARGET, tied);
        insert(THIRD, AUTHORIZED, ACTOR, TARGET, tied);
        insert(FOURTH, REFRESHED, ACTOR, OTHER, tied);

        var first = audit.page(AUTHORIZED, ACTOR, TARGET, null, 2);
        assertThat(first.entries()).extracting(SecurityAudit.Entry::eventId).containsExactly(THIRD, SECOND);
        assertThat(first.nextCursor()).isNotBlank();
        var second = audit.page(AUTHORIZED, ACTOR, TARGET, first.nextCursor(), 2);
        assertThat(second.entries()).extracting(SecurityAudit.Entry::eventId).containsExactly(FIRST);
        assertThat(second.nextCursor()).isNull();
        assertThat(audit.page(null, null, OTHER, null, 1).entries())
                .extracting(SecurityAudit.Entry::eventId)
                .containsExactly(FOURTH);
        assertThat(audit.page("app", ACTOR, TARGET, null, 1).entries()).isEmpty();
    }

    @Test
    void excludesAndPurgesDiscardedHistoryWithoutLosingTheCutoffRow() {
        Instant cutoff = NOW.minus(Duration.ofDays(RETENTION_DAYS));
        insert(FIRST, AUTHORIZED, ACTOR, TARGET, cutoff.minusSeconds(1));
        insert(SECOND, AUTHORIZED, ACTOR, TARGET, cutoff);
        insert(THIRD, AUTHORIZED, ACTOR, TARGET, NOW);

        assertThat(count()).isEqualTo(3);
        assertThat(audit.page(null, null, null, null, null).entries())
                .extracting(SecurityAudit.Entry::eventId)
                .containsExactly(THIRD, SECOND);
        assertThat(audit.purgeExpired()).isEqualTo(1);
        assertThat(count()).isEqualTo(2);
        assertThat(audit.purgeExpired()).isZero();

        var shorter = new SecurityAudit(jdbc, 1, Clock.fixed(NOW, ZoneOffset.UTC));
        assertThat(shorter.purgeExpired()).isEqualTo(1);
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void participatesInExistingTransactionAndRejectsMalformedInputs() {
        transaction.executeWithoutResult(status -> {
            audit.record(AUTHORIZED, ACTOR, TARGET);
            assertThat(count()).isEqualTo(1);
            status.setRollbackOnly();
        });
        assertThat(count()).isZero();
        assertThatIllegalArgumentException().isThrownBy(() -> audit.record("app\nlabel", ACTOR, TARGET));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> audit.page(AUTHORIZED, "actor with spaces", null, null, 2));
        assertThatIllegalArgumentException().isThrownBy(() -> audit.page(null, null, null, "bad!", 2));
        assertThatIllegalArgumentException().isThrownBy(() -> audit.page(null, null, null, null, 0));
    }

    private DriverManagerDataSource configureH2() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        flyway = Flyway.configure()
                .dataSource(source)
                .locations("classpath:jauth/db/migration/h2")
                .load();
        return source;
    }

    private DriverManagerDataSource configurePostgres(String url) {
        String schema = "audit_" + UUID.randomUUID().toString().replace("-", "");
        String schemaUrl = url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema;
        var source = new DriverManagerDataSource(
                schemaUrl,
                System.getenv("JAUTH_TEST_POSTGRES_USERNAME"),
                System.getenv("JAUTH_TEST_POSTGRES_PASSWORD"));
        flyway = Flyway.configure()
                .dataSource(source)
                .schemas(schema)
                .cleanDisabled(false)
                .locations("classpath:jauth/db/migration/postgresql")
                .load();
        return source;
    }

    private int count() {
        return jdbc.queryForObject("select count(*) from jauth_security_audit", Integer.class);
    }

    private void insert(String id, String event, String actor, String target, Instant occurredAt) {
        jdbc.update("""
                insert into jauth_security_audit (event_id, event_type, actor_account_id, target_account_id, occurred_at)
                values (?, ?, ?, ?, ?)
                """, id, event, actor, target, occurredAt.atOffset(ZoneOffset.UTC));
    }
}
