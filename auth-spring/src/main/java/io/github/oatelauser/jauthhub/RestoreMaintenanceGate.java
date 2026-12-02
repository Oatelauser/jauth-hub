package io.github.oatelauser.jauthhub;

import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@DependsOnDatabaseInitialization
final class RestoreMaintenanceGate {

    private static final String MAINTENANCE = "jauth.restore.maintenance";

    private final String generation;

    RestoreMaintenanceGate(JdbcTemplate jdbc, Environment environment) {
        requireNormalMode(environment);
        var control = RestorePreparation.current(jdbc);
        if (control.pending()) {
            throw new IllegalStateException("A database restore still requires reconciliation");
        }
        generation = control.restoreId();
    }

    String generation() {
        return generation;
    }

    static boolean maintenanceEnabled(Environment environment) {
        return Boolean.TRUE.equals(environment.getProperty(MAINTENANCE, Boolean.class, false));
    }

    static void requireNormalMode(Environment environment) {
        if (maintenanceEnabled(environment)) {
            throw new IllegalStateException("Restore maintenance blocks normal authorization server startup");
        }
    }
}
