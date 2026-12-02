package io.github.oatelauser.jauthhub;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

final class RateLimitResponses {

    private static final String NO_STORE = "no-store";
    private static final String LIMIT = "X-RateLimit-Limit";
    private static final String REMAINING = "X-RateLimit-Remaining";
    private static final String RESET = "X-RateLimit-Reset";
    static final List<String> EXPOSED_HEADERS = List.of(LIMIT, REMAINING, RESET, HttpHeaders.RETRY_AFTER);

    private RateLimitResponses() {}

    static void quota(HttpServletResponse response, RequestRateLimits.Attempt attempt) {
        response.setIntHeader(LIMIT, attempt.limit());
        response.setIntHeader(REMAINING, attempt.remaining());
        response.setHeader(RESET, Long.toString(attempt.resetAt()));
    }

    static void reject(HttpServletResponse response, RequestRateLimits.Attempt attempt, boolean oauth)
            throws IOException {
        quota(response, attempt);
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(attempt.retryAfter()));
        response.setHeader(HttpHeaders.CACHE_CONTROL, NO_STORE);
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(oauth ? "{\"error\":\"temporarily_unavailable\"}" : "{\"code\":\"rate_limited\"}");
    }

    static void redirect(HttpServletResponse response, RequestRateLimits.Attempt attempt, String location) {
        quota(response, attempt);
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(attempt.retryAfter()));
        response.setHeader(HttpHeaders.CACHE_CONTROL, NO_STORE);
        response.setStatus(HttpServletResponse.SC_SEE_OTHER);
        response.setHeader(HttpHeaders.LOCATION, location);
    }
}
