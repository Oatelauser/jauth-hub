package io.github.oatelauser.jauthhub;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
final class MfaSecrets {

    private static final String AES = "AES";
    private static final String AEAD = "AES/GCM/NoPadding";
    private static final String HMAC = "HmacSHA256";
    private static final String LOCAL_KEY_FILE = "mfa-key.base64";
    private static final String POSIX_ATTRIBUTE_VIEW = "posix";
    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int ENCRYPTION_OVERHEAD = NONCE_BYTES + TAG_BITS / Byte.SIZE;
    private static final int BITS_PER_BASE64_SYMBOL = 6;
    private static final int SEALED_BYTES = ENCRYPTION_OVERHEAD + TotpCodes.SECRET_BYTES;
    static final int MAX_PROVIDER_SECRET_BYTES = 2048;
    private static final String PROVIDER_CREDENTIAL = "jauth-upstream-credential-v1";
    private static final int RECOVERY_BYTES = 16;
    private static final int MAX_KEY_FILE_BYTES = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final AuthServerProperties properties;
    private final String configuredKey;
    private volatile KeyMaterial cachedKeys;

    MfaSecrets(AuthServerProperties properties, @Value("${JAUTH_MFA_KEY_FILE:}") String configuredKey) {
        this.properties = properties;
        this.configuredKey = configuredKey;
    }

    byte[] newTotpSecret() {
        return randomBytes(TotpCodes.SECRET_BYTES);
    }

    String newRecoveryCode() {
        return encode(randomBytes(RECOVERY_BYTES));
    }

    String seal(String purpose, String accountId, byte[] secret) {
        try {
            byte[] nonce = randomBytes(NONCE_BYTES);
            Cipher cipher = cipher(Cipher.ENCRYPT_MODE, nonce, purpose, accountId);
            byte[] encrypted = cipher.doFinal(secret);
            return encode(ByteBuffer.allocate(NONCE_BYTES + encrypted.length)
                    .put(nonce)
                    .put(encrypted)
                    .array());
        } catch (GeneralSecurityException ex) {
            throw new MfaUnavailableException("MFA credential encryption failed");
        }
    }

    byte[] open(String purpose, String accountId, String sealed) {
        return open(purpose, accountId, sealed, SEALED_BYTES, SEALED_BYTES);
    }

    String sealProviderSecret(String providerId, String secret) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        try {
            if (bytes.length == 0 || bytes.length > MAX_PROVIDER_SECRET_BYTES) {
                throw new IllegalArgumentException("Invalid upstream credential length");
            }
            return seal(PROVIDER_CREDENTIAL, providerId, bytes);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    String openProviderSecret(String providerId, String sealed) {
        byte[] bytes = open(
                PROVIDER_CREDENTIAL,
                providerId,
                sealed,
                ENCRYPTION_OVERHEAD + 1,
                ENCRYPTION_OVERHEAD + MAX_PROVIDER_SECRET_BYTES);
        try {
            return new String(bytes, StandardCharsets.UTF_8);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private byte[] open(String purpose, String accountId, String sealed, int minBytes, int maxBytes) {
        try {
            if (sealed.length() > Math.ceilDiv(maxBytes * Byte.SIZE, BITS_PER_BASE64_SYMBOL)) {
                throw new MfaUnavailableException("MFA credential cannot be read");
            }
            byte[] encoded = Base64.getUrlDecoder().decode(sealed);
            if (encoded.length < minBytes || encoded.length > maxBytes) {
                throw new MfaUnavailableException("MFA credential cannot be read");
            }
            byte[] nonce = Arrays.copyOf(encoded, NONCE_BYTES);
            return cipher(Cipher.DECRYPT_MODE, nonce, purpose, accountId)
                    .doFinal(encoded, NONCE_BYTES, encoded.length - NONCE_BYTES);
        } catch (IllegalArgumentException | GeneralSecurityException ex) {
            throw new MfaUnavailableException("MFA credential cannot be read");
        }
    }

    String recoveryDigest(String accountId, String code) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(keys().recovery());
            mac.update(accountId.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) 0);
            return HexFormat.of().formatHex(mac.doFinal(code.getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException ex) {
            throw new MfaUnavailableException("MFA recovery verification is unavailable");
        }
    }

    private Cipher cipher(int mode, byte[] nonce, String purpose, String accountId) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance(AEAD);
        cipher.init(mode, keys().encryption(), new GCMParameterSpec(TAG_BITS, nonce));
        cipher.updateAAD(purpose.getBytes(StandardCharsets.US_ASCII));
        cipher.updateAAD(new byte[] {0});
        cipher.updateAAD(accountId.getBytes(StandardCharsets.UTF_8));
        return cipher;
    }

    private KeyMaterial keys() {
        KeyMaterial loaded = cachedKeys;
        return loaded != null ? loaded : loadKeys();
    }

    private synchronized KeyMaterial loadKeys() {
        if (cachedKeys != null) {
            return cachedKeys;
        }
        try {
            byte[] master = readKey(keyFile());
            try {
                // Distinct labels give each primitive a separate purpose-specific key.
                Mac mac = Mac.getInstance(HMAC);
                mac.init(new SecretKeySpec(master, HMAC));
                cachedKeys = new KeyMaterial(
                        new SecretKeySpec(
                                mac.doFinal("jauth-mfa-encryption-v1".getBytes(StandardCharsets.US_ASCII)), AES),
                        new SecretKeySpec(
                                mac.doFinal("jauth-mfa-recovery-v1".getBytes(StandardCharsets.US_ASCII)), HMAC));
                return cachedKeys;
            } finally {
                Arrays.fill(master, (byte) 0);
            }
        } catch (IOException | IllegalArgumentException | GeneralSecurityException ex) {
            throw new MfaUnavailableException("MFA key file must contain a Base64-encoded 32-byte key");
        }
    }

    private Path keyFile() throws IOException {
        if (StringUtils.hasText(configuredKey)) {
            return Path.of(configuredKey);
        }
        if (properties.usesHttps()) {
            throw new MfaUnavailableException("JAUTH_MFA_KEY_FILE is required for MFA with an HTTPS issuer");
        }
        return createLocalKeyIfMissing(properties.dataDir().toAbsolutePath());
    }

    private static byte[] readKey(Path keyFile) throws IOException {
        if (Files.size(keyFile) > MAX_KEY_FILE_BYTES) {
            throw new IOException("Oversized MFA key file");
        }
        byte[] master = Base64.getDecoder().decode(Files.readString(keyFile).strip());
        if (master.length != KEY_BYTES) {
            Arrays.fill(master, (byte) 0);
            throw new IOException("Invalid MFA key size");
        }
        return master;
    }

    private static synchronized Path createLocalKeyIfMissing(Path directory) throws IOException {
        Path keyFile = directory.resolve(LOCAL_KEY_FILE);
        if (Files.exists(keyFile, LinkOption.NOFOLLOW_LINKS)) {
            return keyFile;
        }
        Files.createDirectories(directory, ownerPermissions(directory, true));
        try (FileChannel channel = FileChannel.open(
                        directory.resolve(".mfa-key.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                var lock = channel.lock()) {
            if (Files.notExists(keyFile, LinkOption.NOFOLLOW_LINKS)) {
                writeLocalKey(directory, keyFile);
            }
        }
        return keyFile;
    }

    private static void writeLocalKey(Path directory, Path keyFile) throws IOException {
        Path temporary = Files.createTempFile(directory, ".mfa-key-", ".tmp", ownerPermissions(directory, false));
        byte[] master = randomBytes(KEY_BYTES);
        try {
            Files.write(temporary, Base64.getEncoder().encode(master));
            Files.move(temporary, keyFile, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Arrays.fill(master, (byte) 0);
            Files.deleteIfExists(temporary);
        }
    }

    private static FileAttribute<?>[] ownerPermissions(Path location, boolean directory) {
        if (!location.getFileSystem().supportedFileAttributeViews().contains(POSIX_ATTRIBUTE_VIEW)) {
            return new FileAttribute<?>[0];
        }
        var permissions = EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
        if (directory) {
            permissions.add(PosixFilePermission.OWNER_EXECUTE);
        }
        return new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(permissions)};
    }

    private static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private record KeyMaterial(SecretKey encryption, SecretKey recovery) {}
}
