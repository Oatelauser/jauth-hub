package io.github.oatelauser.jauthstarter;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

/**
 * Selects only the settings intended for the authentication listener.
 *
 * @author JAuth Hub contributors
 */
@ConfigurationProperties("jauth.embedded")
record EmbeddedStarterProperties(
        String issuer, Integer port, String dataDir, String uiDirectory, Map<String, String> settings) {

    Map<String, Object> listenerSettings() {
        Assert.hasText(issuer, "jauth.embedded.issuer is required");
        Assert.notNull(port, "jauth.embedded.port is required");
        Assert.hasText(dataDir, "jauth.embedded.data-dir is required");
        var listener = new LinkedHashMap<String, Object>();
        if (settings != null) {
            listener.putAll(settings);
        }
        listener.put("jauth.issuer", issuer);
        listener.put("server.port", port);
        listener.put("jauth.data-dir", dataDir);
        if (StringUtils.hasText(uiDirectory)) {
            listener.put("jauth.embedded.ui-directory", uiDirectory);
        }
        return listener;
    }

    @Override
    public String toString() {
        return "EmbeddedStarterProperties[redacted]";
    }
}
