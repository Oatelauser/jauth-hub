package io.github.oatelauser.jauthhub;

import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import java.io.IOException;
import java.nio.file.Path;
import java.text.ParseException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.health.contributor.Health;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtEncodingException;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

final class SigningKeyLifecycle {

    private static final Logger LOG = LoggerFactory.getLogger(SigningKeyLifecycle.class);
    private static final Pattern FILE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,95}\\.pem");
    private static final Pattern KID = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final long POLL_SECONDS = 30;

    private final SigningKeyProperties properties;
    private final SigningKeyStore store;
    private final TransactionTemplate transactions;
    private final Path directory;
    private final Clock clock;
    private final RSAKey fixedKey;
    private final JwtEncoder fixedEncoder;
    private volatile String overdueKid;

    SigningKeyLifecycle(
            AuthServerProperties server,
            SigningKeyProperties properties,
            SigningKeyStore store,
            PlatformTransactionManager transactions,
            Clock clock) {
        this.properties = properties;
        this.store = store;
        this.transactions = new TransactionTemplate(transactions);
        this.directory = properties.directory();
        this.clock = clock;
        if (directory == null) {
            requireFixedMode();
            this.fixedKey = SigningKeys.load(server);
            this.fixedEncoder = encoder(fixedKey);
            return;
        }
        this.fixedKey = null;
        this.fixedEncoder = null;
        initialize(server.configuredSigningKey());
        if (properties.operation() != null) {
            apply(readOperation(properties.operation()));
        }
        mounted(activeKey());
    }

    JWKSet publishedKeys() {
        if (fixedKey != null) {
            requireFixedMode();
            return new JWKSet(fixedKey.toPublicJWK());
        }
        return new JWKSet(store.publishedKeys(now()).stream()
                .map(SigningKeyLifecycle::publicKey)
                .toList());
    }

    Jwt encode(JwtEncoderParameters parameters) {
        try {
            if (fixedEncoder != null) {
                requireFixedMode();
                return fixedEncoder.encode(parameters);
            }
            RSAKey key = mounted(activeKey());
            var header = JwsHeader.from(parameters.getJwsHeader())
                    .keyId(key.getKeyID())
                    .build();
            return encoder(key).encode(JwtEncoderParameters.from(header, parameters.getClaims()));
        } catch (IllegalStateException exception) {
            throw new JwtEncodingException("The active OIDC signing key is unavailable", exception);
        }
    }

    Health health() {
        try {
            if (fixedKey != null) {
                requireFixedMode();
                return Health.up()
                        .withDetail("mode", "fixed")
                        .withDetail("kid", fixedKey.getKeyID())
                        .build();
            }
            var active = activeKey();
            mounted(active);
            return Health.up()
                    .withDetail("mode", "rotation")
                    .withDetail("kid", active.kid())
                    .withDetail("rotationOverdue", active.kid().equals(overdueKid))
                    .build();
        } catch (IllegalStateException exception) {
            return Health.down()
                    .withDetail("reason", "active signing key mount unavailable")
                    .build();
        }
    }

    @Scheduled(fixedDelay = POLL_SECONDS, timeUnit = TimeUnit.SECONDS)
    void rotateIfDue() {
        if (directory != null) {
            transactions.executeWithoutResult(status -> promoteIfDue(store.lockControl()));
        }
    }

    private void initialize(Path bootstrapFile) {
        transactions.executeWithoutResult(status -> {
            if (store.lockControl().activeKid() != null) {
                return;
            }
            String name = bootstrapName(bootstrapFile);
            RSAKey key = load(name);
            var now = now();
            store.addKey(key, name, now);
            store.switchActive(key.getKeyID(), now, null);
            store.audit("signing.initialized", key.getKeyID());
        });
    }

    private void apply(Operation operation) {
        transactions.executeWithoutResult(status -> {
            var control = store.lockControl();
            if (store.operationApplied(operation.id())) {
                return;
            }
            switch (operation.action()) {
                case "stage" -> stage(control, operation.fileName());
                case "retire" -> emergencyRetire(control, operation);
                default -> throw new IllegalStateException("Unsupported deployment signing operation");
            }
            store.rememberOperation(operation.id());
        });
    }

    private void stage(SigningKeyStore.Control control, String name) {
        if (control.stagedKid() != null || sameActiveFile(name)) {
            throw new IllegalStateException("Stage one replacement signing key in a different mounted file");
        }
        RSAKey key = load(name);
        if (store.key(key.getKeyID()).isPresent()) {
            throw new IllegalStateException("A previously cataloged signing key cannot be staged again");
        }
        store.addKey(key, name, now());
        store.stage(key.getKeyID());
        store.audit("signing.staged", key.getKeyID());
    }

    private void promoteIfDue(SigningKeyStore.Control control) {
        var now = now();
        if (now.isBefore(control.activatedAt().plus(properties.rotationInterval()))) {
            return;
        }
        if (control.stagedKid() == null) {
            warnOverdue(control.activeKid(), "no staged replacement");
            return;
        }
        var next = requiredKey(control.stagedKid());
        if (now.isBefore(next.publishedAt().plus(SigningKeyProperties.JWKS_CACHE))) {
            warnOverdue(control.activeKid(), "waiting for the public key cache window");
            return;
        }
        try {
            mounted(next);
        } catch (IllegalStateException exception) {
            warnOverdue(control.activeKid(), "staged key unavailable on this node");
            return;
        }
        store.retainVerification(control.activeKid(), now.plus(SigningKeyProperties.RETIREMENT_WINDOW));
        store.switchActive(next.kid(), now, null);
        store.audit("signing.activated", next.kid());
        overdueKid = null;
    }

    private void emergencyRetire(SigningKeyStore.Control control, Operation operation) {
        String compromised = operation.compromisedKid();
        if (!KID.matcher(compromised).matches()) {
            throw new IllegalStateException("Emergency signing retirement requires a valid compromised kid");
        }
        requiredKey(compromised);
        if (compromised.equals(control.activeKid())) {
            replaceActive(control, operation.fileName());
        } else if (compromised.equals(control.stagedKid())) {
            store.stage(null);
        }
        store.compromise(compromised);
        store.audit("signing.compromised", compromised);
    }

    private void replaceActive(SigningKeyStore.Control control, String name) {
        if (sameActiveFile(name)) {
            throw new IllegalStateException("Emergency signing replacement requires a different mounted file");
        }
        RSAKey replacement = load(name);
        String kid = replacement.getKeyID();
        var existing = store.key(kid);
        var now = now();
        String staged = control.stagedKid();
        if (existing.isEmpty()) {
            store.addKey(replacement, name, now);
        } else if (kid.equals(staged) && name.equals(existing.get().fileName())) {
            staged = null;
        } else {
            throw new IllegalStateException("Emergency replacement must be a new key or the current staged key");
        }
        store.switchActive(kid, now, staged);
        store.audit("signing.activated", kid);
    }

    private boolean sameActiveFile(String name) {
        return activeKey().fileName().equals(name);
    }

    private void requireFixedMode() {
        if (store.managedCatalogInitialized()) {
            throw new IllegalStateException("This database requires the shared signing key mount");
        }
    }

    private SigningKeyStore.MountedKey activeKey() {
        return store.activeKey().orElseThrow(() -> new IllegalStateException("No active signing key is cataloged"));
    }

    private SigningKeyStore.MountedKey requiredKey(String kid) {
        return store.key(kid).orElseThrow(() -> new IllegalStateException("Signing key is not cataloged"));
    }

    private RSAKey mounted(SigningKeyStore.MountedKey row) {
        RSAKey loaded = load(row.fileName());
        if (!row.kid().equals(loaded.getKeyID())) {
            throw new IllegalStateException("Mounted signing key does not match the cataloged public key");
        }
        return loaded;
    }

    private RSAKey load(String fileName) {
        if (!FILE_NAME.matcher(fileName).matches()) {
            throw new IllegalStateException("Signing key files must be PEM leaf names inside the mounted directory");
        }
        return SigningKeys.loadMounted(directory.resolve(fileName));
    }

    private String bootstrapName(Path path) {
        if (path == null) {
            throw new IllegalStateException("Initializing the signing catalog requires JAUTH_SIGNING_KEY_FILE");
        }
        Path absolute = path.toAbsolutePath().normalize();
        Path fileName = absolute.getFileName();
        if (fileName == null || !directory.equals(absolute.getParent())) {
            throw new IllegalStateException("The initial signing file must be directly inside the mounted directory");
        }
        return fileName.toString();
    }

    private void warnOverdue(String kid, String reason) {
        if (!kid.equals(overdueKid)) {
            overdueKid = kid;
            LOG.warn("OIDC signing key {} is due for rotation. Keeping it active ({})", kid, reason);
        }
    }

    private OffsetDateTime now() {
        return OffsetDateTime.now(clock);
    }

    private static NimbusJwtEncoder encoder(RSAKey key) {
        return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(key)));
    }

    private static JWK publicKey(String json) {
        try {
            return RSAKey.parse(json).toPublicJWK();
        } catch (ParseException exception) {
            throw new IllegalStateException("Invalid public key in the signing catalog", exception);
        }
    }

    private static Operation readOperation(Path file) {
        try {
            Properties operation = LocalAccountImport.readFile(file);
            String id = operation.getProperty("operationId", "");
            String canonical = UUID.fromString(id).toString();
            if (!canonical.equalsIgnoreCase(id)) {
                throw new IllegalArgumentException("Invalid signing operation identifier format");
            }
            return new Operation(
                    canonical,
                    operation.getProperty("action", ""),
                    operation.getProperty("keyFile", ""),
                    operation.getProperty("compromisedKid", ""));
        } catch (IOException | IllegalArgumentException exception) {
            throw new IllegalStateException("Could not read the deployment signing operation file", exception);
        }
    }

    private record Operation(String id, String action, String fileName, String compromisedKid) {}
}
