package io.github.oatelauser.jauthhub.example;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.time.Duration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;

final class ExampleHttpTransport extends SimpleClientHttpRequestFactory {

    ExampleHttpTransport() {
        setConnectTimeout(Duration.ofSeconds(3));
        setReadTimeout(Duration.ofSeconds(5));
    }

    @Override
    protected void prepareConnection(HttpURLConnection connection, String method) throws IOException {
        super.prepareConnection(connection, method);
        // Keep protocol credentials bound to the configured endpoint.
        connection.setInstanceFollowRedirects(false);
    }
}
