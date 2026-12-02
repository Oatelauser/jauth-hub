package io.github.oatelauser.jauthhub;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.net.URI;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

@Component
final class UpstreamProviderStore {

    private static final String GITHUB_ID = "github";
    private static final String GOOGLE_ID = "google";
    private static final String GITHUB_ISSUER = "https://github.com";
    private static final String GOOGLE_ISSUER = "https://accounts.google.com";
    private static final Pattern GENERIC_PROVIDER_ID = Pattern.compile("oidc-[a-z0-9](?:[a-z0-9-]{0,57}[a-z0-9])?");
    private static final int MAX_NAME = 120;
    private static final int MAX_CLIENT_ID = 512;
    private static final Endpoints GITHUB_ENDPOINTS = new Endpoints(
            URI.create(GITHUB_ISSUER + "/login/oauth/authorize"),
            URI.create(GITHUB_ISSUER + "/login/oauth/access_token"),
            null,
            URI.create("https://api.github.com/user"),
            true);
    private static final Endpoints GOOGLE_ENDPOINTS = new Endpoints(
            URI.create(GOOGLE_ISSUER + "/o/oauth2/v2/auth"),
            URI.create("https://oauth2.googleapis.com/token"),
            URI.create("https://www.googleapis.com/oauth2/v3/certs"),
            null,
            false);
    private static final String SELECT_CONFIGURATIONS = """
            select provider_id, provider_kind, display_name, issuer, client_id, enabled, trust_verified_email,
                configuration_version, updated_at, authorization_uri, token_uri, jwk_set_uri, user_info_uri,
                client_secret_post
            from jauth_upstream_provider
            """;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final MfaSecrets secrets;
    private final TrustedOidcDiscovery discovery;

    UpstreamProviderStore(
            JdbcTemplate jdbc, PlatformTransactionManager manager, MfaSecrets secrets, TrustedOidcDiscovery discovery) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
        this.secrets = secrets;
        this.discovery = discovery;
    }

    List<Provider> list() {
        return jdbc.query(SELECT_CONFIGURATIONS + "order by provider_id", (row, index) -> readProvider(row));
    }

    Optional<Provider> find(String id) {
        return jdbc
                .query(SELECT_CONFIGURATIONS + "where provider_id = ?", (row, index) -> readProvider(row), id)
                .stream()
                .findFirst();
    }

    boolean enabledForLogin(Provider provider) {
        return provider.enabled()
                && (provider.kind() != Kind.OIDC || discovery.permits(provider.issuer(), provider.endpoints()));
    }

    Optional<LoginCredentials> loginCredentials(String id) {
        var stored = jdbc
                .query(
                        """
                select * from jauth_upstream_provider where provider_id = ? and enabled = true
                """,
                        (row, index) -> new SealedProvider(readProvider(row), row.getString("sealed_client_secret")),
                        id)
                .stream()
                .filter(value -> enabledForLogin(value.provider()))
                .findFirst();
        return stored.map(this::openCredentials);
    }

    Provider create(String actor, CreateDraft draft) {
        requireAdmin(actor, false);
        validateIdentity(draft);
        validateFields(draft.displayName(), draft.clientId(), draft.kind(), draft.trustVerifiedEmail());
        String issuer = issuerOf(draft);
        Endpoints endpoints = resolveEndpoints(draft.kind(), issuer);
        String sealed = seal(draft.id(), draft.clientSecret());
        try {
            return transactions.execute(status -> {
                requireAdmin(actor, true);
                insert(draft, issuer, endpoints, sealed);
                audit(actor, draft.id(), "provider.created");
                return find(draft.id()).orElseThrow(UpstreamProviderStore::notFound);
            });
        } catch (DuplicateKeyException ex) {
            throw problem(UpstreamConfigurationException.Reason.CONFLICT);
        }
    }

    Provider update(String actor, String id, long expectedVersion, UpdateDraft draft) {
        requireAdmin(actor, false);
        Provider existing = current(id, expectedVersion);
        validateFields(draft.displayName(), draft.clientId(), existing.kind(), draft.trustVerifiedEmail());
        if (draft.clientSecret() == null && !existing.clientId().equals(draft.clientId())) {
            throw problem(UpstreamConfigurationException.Reason.INVALID_INPUT);
        }
        String sealed = draft.clientSecret() == null ? null : seal(id, draft.clientSecret());
        Endpoints endpoints = resolveEndpoints(existing.kind(), existing.issuer());
        return transactions.execute(status -> {
            requireAdmin(actor, true);
            int updated = save(id, expectedVersion, draft, endpoints, sealed);
            if (updated == 0) {
                throw problem(UpstreamConfigurationException.Reason.CONFLICT);
            }
            audit(actor, id, "provider.updated");
            return find(id).orElseThrow(UpstreamProviderStore::notFound);
        });
    }

    Provider setEnabled(String actor, String id, long expectedVersion, boolean enabled) {
        return transactions.execute(status -> {
            requireAdmin(actor, true);
            Provider existing = current(id, expectedVersion);
            if (enabled
                    && existing.kind() == Kind.OIDC
                    && !discovery.permits(existing.issuer(), existing.endpoints())) {
                throw problem(UpstreamConfigurationException.Reason.ISSUER_NOT_ALLOWED);
            }
            if (existing.enabled() == enabled) {
                return existing;
            }
            int updated = jdbc.update("""
                    update jauth_upstream_provider
                    set enabled = ?, configuration_version = configuration_version + 1, updated_at = current_timestamp
                    where provider_id = ? and configuration_version = ?
                    """, enabled, id, expectedVersion);
            if (updated == 0) {
                throw problem(UpstreamConfigurationException.Reason.CONFLICT);
            }
            audit(actor, id, enabled ? "provider.enabled" : "provider.disabled");
            return find(id).orElseThrow(UpstreamProviderStore::notFound);
        });
    }

    private void insert(CreateDraft draft, String issuer, Endpoints endpoints, String sealed) {
        jdbc.update(
                """
                insert into jauth_upstream_provider (
                    provider_id, provider_kind, display_name, issuer, client_id, sealed_client_secret,
                    authorization_uri, token_uri, jwk_set_uri, user_info_uri, client_secret_post,
                    enabled, trust_verified_email)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                draft.id(),
                draft.kind().name(),
                draft.displayName().strip(),
                issuer,
                draft.clientId(),
                sealed,
                endpoints.authorizationUri().toString(),
                endpoints.tokenUri().toString(),
                nullable(endpoints.jwkSetUri()),
                nullable(endpoints.userInfoUri()),
                endpoints.clientSecretPost(),
                draft.enabled(),
                draft.trustVerifiedEmail());
    }

    private int save(String id, long expectedVersion, UpdateDraft draft, Endpoints endpoints, String sealed) {
        return jdbc.update(
                """
                update jauth_upstream_provider
                set display_name = ?, client_id = ?, sealed_client_secret = coalesce(?, sealed_client_secret),
                    authorization_uri = ?, token_uri = ?, jwk_set_uri = ?, user_info_uri = ?, client_secret_post = ?,
                    enabled = ?, trust_verified_email = ?, configuration_version = configuration_version + 1,
                    updated_at = current_timestamp
                where provider_id = ? and configuration_version = ?
                """,
                draft.displayName().strip(),
                draft.clientId(),
                sealed,
                endpoints.authorizationUri().toString(),
                endpoints.tokenUri().toString(),
                nullable(endpoints.jwkSetUri()),
                nullable(endpoints.userInfoUri()),
                endpoints.clientSecretPost(),
                draft.enabled(),
                draft.trustVerifiedEmail(),
                id,
                expectedVersion);
    }

    private Provider current(String id, long expectedVersion) {
        Provider existing = find(id).orElseThrow(UpstreamProviderStore::notFound);
        if (existing.version() != expectedVersion) {
            throw problem(UpstreamConfigurationException.Reason.CONFLICT);
        }
        return existing;
    }

    private LoginCredentials openCredentials(SealedProvider value) {
        try {
            return new LoginCredentials(
                    value.provider(),
                    secrets.openProviderSecret(value.provider().id(), value.sealedSecret()));
        } catch (MfaUnavailableException ex) {
            throw problem(UpstreamConfigurationException.Reason.CREDENTIALS_UNAVAILABLE);
        }
    }

    private String seal(String id, String secret) {
        if (!StringUtils.hasText(secret)
                || secret.length() > MfaSecrets.MAX_PROVIDER_SECRET_BYTES
                || secret.codePoints().anyMatch(Character::isISOControl)) {
            throw problem(UpstreamConfigurationException.Reason.INVALID_INPUT);
        }
        try {
            return secrets.sealProviderSecret(id, secret);
        } catch (IllegalArgumentException ex) {
            throw problem(UpstreamConfigurationException.Reason.INVALID_INPUT);
        } catch (MfaUnavailableException ex) {
            throw problem(UpstreamConfigurationException.Reason.CREDENTIALS_UNAVAILABLE);
        }
    }

    private void requireAdmin(String actor, boolean lock) {
        var roles = lock
                ? jdbc.queryForList(
                        "select is_admin from jauth_local_account where id = ? and enabled = true for update",
                        Boolean.class,
                        actor)
                : jdbc.queryForList(
                        "select is_admin from jauth_local_account where id = ? and enabled = true",
                        Boolean.class,
                        actor);
        if (!roles.contains(Boolean.TRUE)) {
            throw problem(UpstreamConfigurationException.Reason.FORBIDDEN);
        }
    }

    private void audit(String actor, String id, String event) {
        jdbc.update("""
                insert into jauth_security_audit (event_id, event_type, actor_account_id, provider_id)
                values (?, ?, ?, ?)
                """, UUID.randomUUID().toString(), event, actor, id);
    }

    private static void validateIdentity(CreateDraft draft) {
        if (draft.kind() == null || !StringUtils.hasText(draft.id())) {
            throw problem(UpstreamConfigurationException.Reason.INVALID_INPUT);
        }
        boolean validId = switch (draft.kind()) {
            case GITHUB -> GITHUB_ID.equals(draft.id());
            case GOOGLE -> GOOGLE_ID.equals(draft.id());
            case OIDC -> GENERIC_PROVIDER_ID.matcher(draft.id()).matches();
            default -> false;
        };
        if (!validId) {
            throw problem(UpstreamConfigurationException.Reason.INVALID_INPUT);
        }
    }

    private static String issuerOf(CreateDraft draft) {
        String issuer = switch (draft.kind()) {
            case GITHUB -> GITHUB_ISSUER;
            case GOOGLE -> GOOGLE_ISSUER;
            case OIDC -> draft.issuer();
            default -> null;
        };
        boolean mismatchedIssuer = draft.issuer() != null && !Objects.equals(issuer, draft.issuer());
        if (!StringUtils.hasText(issuer)
                || issuer.length() > TrustedOidcDiscovery.MAX_ISSUER_LENGTH
                || mismatchedIssuer) {
            throw problem(UpstreamConfigurationException.Reason.INVALID_INPUT);
        }
        return issuer;
    }

    private Endpoints resolveEndpoints(Kind kind, String issuer) {
        return switch (kind) {
            case GITHUB -> GITHUB_ENDPOINTS;
            case GOOGLE -> GOOGLE_ENDPOINTS;
            case OIDC -> discovery.discover(issuer);
            default -> throw problem(UpstreamConfigurationException.Reason.INVALID_INPUT);
        };
    }

    private static void validateFields(String name, String clientId, Kind kind, boolean trustEmail) {
        boolean untrustedEmail = kind == Kind.GITHUB && trustEmail;
        if (!validText(name, MAX_NAME) || !validText(clientId, MAX_CLIENT_ID) || untrustedEmail) {
            throw problem(UpstreamConfigurationException.Reason.INVALID_INPUT);
        }
    }

    private static boolean validText(String value, int maxLength) {
        return StringUtils.hasText(value)
                && value.length() <= maxLength
                && value.codePoints().noneMatch(Character::isISOControl);
    }

    private static Provider readProvider(ResultSet row) throws SQLException {
        var endpoints = new Endpoints(
                URI.create(row.getString("authorization_uri")),
                URI.create(row.getString("token_uri")),
                uri(row.getString("jwk_set_uri")),
                uri(row.getString("user_info_uri")),
                row.getBoolean("client_secret_post"));
        return new Provider(
                row.getString("provider_id"),
                Kind.valueOf(row.getString("provider_kind")),
                row.getString("display_name"),
                row.getString("issuer"),
                row.getString("client_id"),
                row.getBoolean("enabled"),
                row.getBoolean("trust_verified_email"),
                row.getLong("configuration_version"),
                row.getObject("updated_at", OffsetDateTime.class),
                endpoints);
    }

    private static URI uri(String value) {
        return value == null ? null : URI.create(value);
    }

    private static String nullable(URI uri) {
        return uri == null ? null : uri.toString();
    }

    private static UpstreamConfigurationException notFound() {
        return problem(UpstreamConfigurationException.Reason.NOT_FOUND);
    }

    private static UpstreamConfigurationException problem(UpstreamConfigurationException.Reason reason) {
        return new UpstreamConfigurationException(reason);
    }

    enum Kind {
        /** OAuth login against the fixed GitHub endpoints. */
        GITHUB,
        /** OIDC login against the fixed Google endpoints. */
        GOOGLE,
        /** OIDC login against an exact deployment-approved issuer. */
        OIDC
    }

    record Endpoints(URI authorizationUri, URI tokenUri, URI jwkSetUri, URI userInfoUri, boolean clientSecretPost) {}

    record Provider(
            String id,
            Kind kind,
            String displayName,
            String issuer,
            String clientId,
            boolean enabled,
            boolean trustVerifiedEmail,
            long version,
            OffsetDateTime updatedAt,
            Endpoints endpoints) {}

    record CreateDraft(
            String id,
            Kind kind,
            String displayName,
            String issuer,
            String clientId,
            @JsonIgnore String clientSecret,
            boolean enabled,
            boolean trustVerifiedEmail) {
        @Override
        public String toString() {
            return "CreateDraft[providerId=" + id + "]";
        }
    }

    record UpdateDraft(
            String displayName,
            String clientId,
            @JsonIgnore String clientSecret,
            boolean enabled,
            boolean trustVerifiedEmail) {
        @Override
        public String toString() {
            return "UpdateDraft[configuration]";
        }
    }

    record LoginCredentials(Provider provider, @JsonIgnore String clientSecret) {
        @Override
        public String toString() {
            return "LoginCredentials[providerId=" + provider.id() + "]";
        }
    }

    private record SealedProvider(Provider provider, String sealedSecret) {
        @Override
        public String toString() {
            return "SealedProvider[providerId=" + provider.id() + "]";
        }
    }
}
