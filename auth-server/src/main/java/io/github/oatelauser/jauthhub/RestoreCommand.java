package io.github.oatelauser.jauthhub;

import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.util.StringUtils;

@ImportAutoConfiguration({
    DataSourceAutoConfiguration.class,
    JdbcTemplateAutoConfiguration.class,
    DataSourceTransactionManagerAutoConfiguration.class
})
final class RestoreCommand {

    private static final Logger LOG = LoggerFactory.getLogger(RestoreCommand.class);
    private static final int COMMAND_LENGTH = 3;
    private static final String PREPARE = "prepare";
    private static final String RECONCILE = "reconcile";
    private static final String H2_URL_PREFIX = "jdbc:h2:file:";
    private static final String POSTGRES_URL_PREFIX = "jdbc:postgresql:";
    private static final String H2_MUST_EXIST = "IFEXISTS=TRUE";
    private static final List<String> REPLAYABLE_FILES = List.of(
            "JAUTH_LOCAL_ACCOUNT_FILE",
            "jauth.local-account-file",
            "JAUTH_ADMIN_BOOTSTRAP_FILE",
            "JAUTH_ADMIN_RECOVERY_FILE",
            "JAUTH_SIGNING_OPERATION_FILE",
            "jauth.signing.operation-file");

    private RestoreCommand() {}

    static boolean matches(String[] args) {
        return args.length > 0 && "restore".equals(args[0]);
    }

    static void run(String[] args) {
        if (args.length != COMMAND_LENGTH) {
            throw new IllegalArgumentException(
                    "Usage: restore prepare <snapshot-ref> or restore reconcile <review-file>");
        }
        String value = args[2];
        switch (args[1]) {
            case PREPARE -> prepare(value);
            case RECONCILE -> reconcile(RestoreReview.read(Path.of(value)));
            default ->
                throw new IllegalArgumentException(
                        "Usage: restore prepare <snapshot-ref> or restore reconcile <review-file>");
        }
    }

    private static void prepare(String snapshotRef) {
        RestoreReview.requireReference(snapshotRef);
        var app = application();
        try (var context = app.run("--spring.main.web-application-type=none", "--spring.main.banner-mode=off")) {
            migrateExistingDatabase(context.getBean(DataSource.class));
            var restore = new RestorePreparation(
                    context.getBean(JdbcTemplate.class),
                    context.getBean(PlatformTransactionManager.class),
                    Clock.systemUTC());
            String restoreId = restore.prepare(snapshotRef);
            LOG.info("Prepared snapshot {} as restore {}. Maintenance remains required", snapshotRef, restoreId);
        }
    }

    private static void reconcile(RestoreReview review) {
        // Reconciling a mismatched or absent review must never apply pending schema migrations.
        var app = application();
        try (var context = app.run("--spring.main.web-application-type=none", "--spring.main.banner-mode=off")) {
            var restore = new RestorePreparation(
                    context.getBean(JdbcTemplate.class),
                    context.getBean(PlatformTransactionManager.class),
                    Clock.systemUTC());
            restore.reconcile(review);
            LOG.info("Reconciled restore {} using review {}", review.restoreId(), review.reviewRef());
        }
    }

    private static SpringApplication application() {
        var app = new SpringApplication(RestoreCommand.class);
        app.addInitializers(context -> requireMaintenance(context.getEnvironment()));
        return app;
    }

    private static void requireMaintenance(Environment environment) {
        if (!RestoreMaintenanceGate.maintenanceEnabled(environment)) {
            throw new IllegalStateException("Restore requires JAUTH_RESTORE_MAINTENANCE=true");
        }
        if (REPLAYABLE_FILES.stream().map(environment::getProperty).anyMatch(StringUtils::hasText)) {
            throw new IllegalStateException("Unmount bootstrap, administrator recovery and signing operation files");
        }
        String url = environment.getRequiredProperty("spring.datasource.url");
        if (url.startsWith(POSTGRES_URL_PREFIX)) {
            return;
        }
        if (!url.startsWith(H2_URL_PREFIX)
                || Arrays.stream(url.split(";")).noneMatch(H2_MUST_EXIST::equalsIgnoreCase)) {
            throw new IllegalStateException(
                    "Restore requires PostgreSQL or an existing H2 file URL with IFEXISTS=TRUE");
        }
    }

    private static void migrateExistingDatabase(DataSource dataSource) {
        String vendor = databaseVendor(dataSource);
        var flyway = Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:jauth/db/migration/" + vendor)
                .load();
        if (flyway.info().applied().length == 0) {
            throw new IllegalStateException("Restore requires an existing JAuth Hub database with applied migrations");
        }
        flyway.migrate();
    }

    private static String databaseVendor(DataSource source) {
        try (var connection = source.getConnection()) {
            return switch (connection.getMetaData().getDatabaseProductName()) {
                case "H2" -> "h2";
                case "PostgreSQL" -> "postgresql";
                default -> throw new IllegalStateException("Restore supports H2 and PostgreSQL");
            };
        } catch (SQLException exception) {
            throw new IllegalStateException("Could not identify the restored database", exception);
        }
    }
}
