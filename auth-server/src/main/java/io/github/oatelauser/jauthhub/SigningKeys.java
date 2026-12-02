package io.github.oatelauser.jauthhub;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;

/**
 * Loads the deployment's signing key or creates the key for a local installation.
 */
final class SigningKeys {

    private static final String RSA = "RSA";
    private static final int RSA_KEY_BITS = 2048;
    private static final String PEM_START = "-----BEGIN PRIVATE KEY-----";
    private static final String PEM_END = "-----END PRIVATE KEY-----";
    private static final String LOCAL_KEY_FILE = "signing-key.pem";

    private SigningKeys() {}

    static RSAKey load(AuthServerProperties properties) {
        try {
            Path keyFile = properties.configuredSigningKey();
            if (keyFile == null) {
                if (properties.usesHttps()) {
                    throw new IllegalStateException("jauth.signing-key-file is required for an HTTPS issuer");
                }
                keyFile = createLocalKeyIfMissing(properties.dataDir().toAbsolutePath());
            }
            return readKey(keyFile);
        } catch (IOException | GeneralSecurityException | JOSEException | IllegalArgumentException ex) {
            throw new IllegalStateException("Could not load a PKCS#8 RSA signing key of at least 2048 bits", ex);
        }
    }

    private static RSAKey readKey(Path keyFile) throws IOException, GeneralSecurityException, JOSEException {
        String pem = Files.readString(keyFile).strip();
        if (!pem.startsWith(PEM_START) || !pem.endsWith(PEM_END)) {
            throw new IllegalArgumentException("Signing key must be an unencrypted PKCS#8 PEM file");
        }
        String encoded = pem.substring(PEM_START.length(), pem.length() - PEM_END.length())
                .replaceAll("\\s+", "");
        KeyFactory keyFactory = KeyFactory.getInstance(RSA);
        PrivateKey key = keyFactory.generatePrivate(
                new PKCS8EncodedKeySpec(Base64.getDecoder().decode(encoded)));
        if (!(key instanceof RSAPrivateCrtKey privateKey)
                || privateKey.getModulus().bitLength() < RSA_KEY_BITS) {
            throw new IllegalArgumentException("Signing key must be an RSA CRT key of at least 2048 bits");
        }
        var publicSpec = new RSAPublicKeySpec(privateKey.getModulus(), privateKey.getPublicExponent());
        return new RSAKey.Builder((RSAPublicKey) keyFactory.generatePublic(publicSpec))
                .privateKey(privateKey)
                .algorithm(JWSAlgorithm.RS256)
                .keyUse(KeyUse.SIGNATURE)
                .keyIDFromThumbprint()
                .build();
    }

    private static synchronized Path createLocalKeyIfMissing(Path directory)
            throws IOException, GeneralSecurityException {
        Path keyFile = directory.resolve(LOCAL_KEY_FILE);
        if (Files.exists(keyFile, LinkOption.NOFOLLOW_LINKS)) {
            return keyFile;
        }
        boolean posix = directory.getFileSystem().supportedFileAttributeViews().contains("posix");
        Files.createDirectories(directory, permissions(posix, "rwx------"));
        // The lock and atomic move prevent parallel startups and interrupted writes from replacing a published key.
        try (FileChannel channel = FileChannel.open(
                        directory.resolve(".signing-key.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                var lock = channel.lock()) {
            if (Files.notExists(keyFile, LinkOption.NOFOLLOW_LINKS)) {
                writeLocalKey(directory, keyFile, posix);
            }
        }
        return keyFile;
    }

    private static void writeLocalKey(Path directory, Path keyFile, boolean posix)
            throws IOException, GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance(RSA);
        generator.initialize(RSA_KEY_BITS);
        String encoded = Base64.getMimeEncoder(64, new byte[] {'\n'})
                .encodeToString(generator.generateKeyPair().getPrivate().getEncoded());
        Path temporaryKey = Files.createTempFile(directory, ".signing-key-", ".tmp", permissions(posix, "rw-------"));
        try {
            Files.writeString(temporaryKey, PEM_START + "\n" + encoded + "\n" + PEM_END + "\n");
            Files.move(temporaryKey, keyFile, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporaryKey);
        }
    }

    private static FileAttribute<?>[] permissions(boolean posix, String mode) {
        return posix
                ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(mode))}
                : new FileAttribute<?>[0];
    }
}
