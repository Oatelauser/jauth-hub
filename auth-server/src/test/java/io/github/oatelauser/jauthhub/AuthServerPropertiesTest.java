package io.github.oatelauser.jauthhub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.net.URI;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AuthServerPropertiesTest {

    @TempDir
    private Path dataDir;

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://auth.example.test",
                "https://auth.example.test/",
                "https://user@auth.example.test",
                "https://auth.example.test?tenant=1",
                "https://auth.example.test#app"
            })
    void rejectsUnsafeOrUnsupportedIssuer(String issuer) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new AuthServerProperties(URI.create(issuer), dataDir, ""));
    }

    @Test
    void httpsIssuerRequiresExplicitMountedKey() {
        URI issuer = URI.create("https://auth.example.test");
        var missing = new AuthServerProperties(issuer, dataDir, "");
        assertThatIllegalStateException()
                .isThrownBy(() -> SigningKeys.load(missing))
                .withMessageContaining("jauth.signing-key-file is required");
        assertThat(dataDir.resolve("signing-key.pem")).doesNotExist();

        var local = new AuthServerProperties(URI.create("http://127.0.0.1:8080"), dataDir, "");
        var mounted = new AuthServerProperties(
                issuer, dataDir, dataDir.resolve("signing-key.pem").toString());
        String localKeyId = SigningKeys.load(local).getKeyID();
        assertThat(SigningKeys.load(mounted).getKeyID()).isEqualTo(localKeyId);
    }
}
