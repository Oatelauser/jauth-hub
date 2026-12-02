package io.github.oatelauser.jauthhub;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

@Component
final class FreshAuthentication {

    private final BrowserSessionPolicy policy;

    FreshAuthentication(BrowserSessionPolicy policy) {
        this.policy = policy;
    }

    void require(Authentication authentication) {
        if (!isFresh(authentication)) {
            throw new RequiredException();
        }
    }

    boolean isFresh(Authentication authentication) {
        return isFresh(authentication.getDetails(), Instant.now());
    }

    private boolean isFresh(Object value, Instant now) {
        if (!(value instanceof Map<?, ?> details)
                || !(details.get(BrowserSessionLifetimeFilter.AUTH_TIME) instanceof String timestamp)) {
            return false;
        }
        try {
            var time = Instant.parse(timestamp);
            return !time.isAfter(now) && now.isBefore(time.plus(policy.sensitiveFreshness()));
        } catch (DateTimeParseException ex) {
            return false;
        }
    }

    static final class RequiredException extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
}
