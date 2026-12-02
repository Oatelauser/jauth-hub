package io.github.oatelauser.jauthhub;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.HexFormat;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.endpoint.OidcParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;

/** Stores only digests of codes and token values. */
final class DigestAuthorizationServiceImpl implements OAuth2AuthorizationService {

    private static final String PREFIX = "sha256:";
    static final OAuth2TokenType CODE = new OAuth2TokenType(OAuth2ParameterNames.CODE);
    private static final OAuth2TokenType ID_TOKEN = new OAuth2TokenType(OidcParameterNames.ID_TOKEN);
    private final OAuth2AuthorizationService store;
    private final TokenFamilies families;
    private final GrantCatalogPolicy catalog;

    DigestAuthorizationServiceImpl(
            OAuth2AuthorizationService store, TokenFamilies families, GrantCatalogPolicy catalog) {
        this.store = store;
        this.families = families;
        this.catalog = catalog;
    }

    @Override
    public void save(OAuth2Authorization authorization) {
        OAuth2Authorization.Builder builder = OAuth2Authorization.from(catalog.stamp(authorization));
        var code = authorization.getToken(OAuth2AuthorizationCode.class);
        if (code != null) {
            replaceCode(builder, code.getToken(), storedValue(code.getToken().getTokenValue()));
        }
        var access = authorization.getAccessToken();
        if (access != null) {
            replaceAccessToken(
                    builder, access.getToken(), storedValue(access.getToken().getTokenValue()));
        }
        var refresh = authorization.getRefreshToken();
        if (refresh != null) {
            replaceRefreshToken(
                    builder, refresh.getToken(), storedValue(refresh.getToken().getTokenValue()));
        }
        var idToken = authorization.getToken(OidcIdToken.class);
        if (idToken != null) {
            replaceIdToken(
                    builder, idToken.getToken(), storedValue(idToken.getToken().getTokenValue()));
        }
        store.save(builder.build());
    }

    @Override
    public void remove(OAuth2Authorization authorization) {
        store.remove(authorization);
    }

    @Override
    public OAuth2Authorization findById(String id) {
        return store.findById(id);
    }

    @Override
    public OAuth2Authorization findByToken(String token, OAuth2TokenType tokenType) {
        if (tokenType == null) {
            var access = findByToken(token, OAuth2TokenType.ACCESS_TOKEN);
            if (access != null) {
                return access;
            }
            var refresh = findByToken(token, OAuth2TokenType.REFRESH_TOKEN);
            if (refresh != null) {
                return refresh;
            }
            var code = findByToken(token, CODE);
            return code != null ? code : findByToken(token, ID_TOKEN);
        }
        boolean bearer =
                OAuth2TokenType.ACCESS_TOKEN.equals(tokenType) || OAuth2TokenType.REFRESH_TOKEN.equals(tokenType);
        if (!CODE.equals(tokenType) && !bearer && !ID_TOKEN.equals(tokenType)) {
            var stored = store.findByToken(token, tokenType);
            return stored != null && catalog.isCurrent(stored) ? stored : null;
        }
        // Rehydrate only the presented value for Spring's token equality checks and keep its metadata.
        OAuth2Authorization stored = store.findByToken(digest(token), tokenType);
        if (stored == null || !catalog.isCurrent(stored)) {
            return null;
        }
        if (bearer && !families.isEffective(stored, Instant.now())) {
            return null;
        }
        return restorePresentedValue(stored, token, tokenType);
    }

    private OAuth2Authorization restorePresentedValue(OAuth2Authorization stored, String value, OAuth2TokenType type) {
        OAuth2Authorization.Builder builder = OAuth2Authorization.from(stored);
        if (CODE.equals(type)) {
            var code = stored.getToken(OAuth2AuthorizationCode.class);
            if (code == null) {
                return null;
            }
            replaceCode(builder, code.getToken(), value);
        } else if (OAuth2TokenType.ACCESS_TOKEN.equals(type)) {
            var access = stored.getAccessToken();
            if (access == null) {
                return null;
            }
            replaceAccessToken(builder, access.getToken(), value);
        } else if (OAuth2TokenType.REFRESH_TOKEN.equals(type)) {
            var refresh = stored.getRefreshToken();
            if (refresh == null) {
                return null;
            }
            replaceRefreshToken(builder, refresh.getToken(), value);
            restoreRefreshAuthenticationTime(builder, stored);
        } else {
            var idToken = stored.getToken(OidcIdToken.class);
            if (idToken == null) {
                return null;
            }
            replaceIdToken(builder, idToken.getToken(), value);
        }
        return builder.build();
    }

    private static void replaceCode(OAuth2Authorization.Builder builder, OAuth2AuthorizationCode code, String value) {
        builder.token(new OAuth2AuthorizationCode(value, code.getIssuedAt(), code.getExpiresAt()));
    }

    private static void replaceAccessToken(OAuth2Authorization.Builder builder, OAuth2AccessToken token, String value) {
        builder.token(new OAuth2AccessToken(
                token.getTokenType(), value, token.getIssuedAt(), token.getExpiresAt(), token.getScopes()));
    }

    private static void replaceRefreshToken(
            OAuth2Authorization.Builder builder, OAuth2RefreshToken token, String value) {
        builder.refreshToken(new OAuth2RefreshToken(value, token.getIssuedAt(), token.getExpiresAt()));
    }

    private static void replaceIdToken(OAuth2Authorization.Builder builder, OidcIdToken token, String value) {
        var claims = new HashMap<>(token.getClaims());
        // The JDBC mapper accepts Instant for timestamps, while the signed token carries a NumericDate.
        if (claims.get(IdTokenClaimNames.AUTH_TIME) instanceof Number authenticationTime) {
            claims.put(IdTokenClaimNames.AUTH_TIME, Instant.ofEpochSecond(authenticationTime.longValue()));
        } else if (claims.get(IdTokenClaimNames.AUTH_TIME) instanceof Date authenticationTime) {
            claims.put(IdTokenClaimNames.AUTH_TIME, authenticationTime.toInstant());
        }
        builder.token(
                new OidcIdToken(value, token.getIssuedAt(), token.getExpiresAt(), claims),
                metadata -> metadata.put(OAuth2Authorization.Token.CLAIMS_METADATA_NAME, claims));
    }

    private static void restoreRefreshAuthenticationTime(
            OAuth2Authorization.Builder builder, OAuth2Authorization stored) {
        var wrapped = stored.getToken(OidcIdToken.class);
        if (wrapped == null) {
            return;
        }
        var token = wrapped.getToken();
        var claims = new HashMap<>(token.getClaims());
        // Spring 7.2's refresh generator reads auth_time as Date, while its JDBC codec uses Instant.
        if (claims.get(IdTokenClaimNames.AUTH_TIME) instanceof Instant authenticationTime) {
            claims.put(IdTokenClaimNames.AUTH_TIME, Date.from(authenticationTime));
            builder.token(new OidcIdToken(token.getTokenValue(), token.getIssuedAt(), token.getExpiresAt(), claims));
        }
    }

    private static String storedValue(String value) {
        return value.startsWith(PREFIX) ? value : digest(value);
    }

    static String digest(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return PREFIX + HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
