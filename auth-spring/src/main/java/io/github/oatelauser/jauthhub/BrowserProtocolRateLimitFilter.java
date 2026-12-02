package io.github.oatelauser.jauthhub;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Locale;
import org.springframework.http.HttpMethod;
import org.springframework.web.filter.OncePerRequestFilter;

final class BrowserProtocolRateLimitFilter extends OncePerRequestFilter {

    private static final int MAX_USERNAME_LENGTH = 128;
    private static final String LOGIN = "/api/session/login";
    private static final String MFA_VERIFY = "/api/session/mfa/verify";
    private static final String EXTERNAL_SIGNUP = "/api/session/external-signup";
    private static final String EXTERNAL_RESEND = EXTERNAL_SIGNUP + "/resend";
    private static final String EXTERNAL_VERIFY = EXTERNAL_SIGNUP + "/verify";
    private static final String FETCH_MODE_HEADER = "Sec-Fetch-Mode";
    private static final String NAVIGATION_MODE = "navigate";
    private final RequestRateLimits limits;
    private final RateLimitPolicy policy;

    BrowserProtocolRateLimitFilter(RequestRateLimits limits, RateLimitPolicy policy) {
        this.limits = limits;
        this.policy = policy;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain next)
            throws ServletException, IOException {
        String path = request.getServletPath();
        int limit = HttpMethod.POST.matches(request.getMethod()) ? peerLimit(path) : 0;
        if (limit == 0) {
            next.doFilter(request, response);
            return;
        }
        String peer = request.getRemoteAddr();
        var attempt = limits.take("peer:" + peerBucket(path) + ":" + peer, limit);
        if (attempt.accepted() && LOGIN.equals(path)) {
            attempt = limits.take(
                    "login:" + peer + ":" + loginKey(request.getParameter("username")), policy.loginAccountPeer());
        }
        if (attempt.accepted()) {
            RateLimitResponses.quota(response, attempt);
            next.doFilter(request, response);
            return;
        }
        String location = navigationLocation(request, path);
        if (location != null) {
            RateLimitResponses.redirect(response, attempt, location);
            return;
        }
        RateLimitResponses.reject(response, attempt, path.startsWith("/oauth2/"));
    }

    private int peerLimit(String path) {
        return switch (path) {
            case LOGIN -> policy.loginPeer();
            case "/api/session/registration",
                    "/api/session/registration/verify",
                    "/api/session/password-recovery",
                    EXTERNAL_SIGNUP,
                    EXTERNAL_RESEND,
                    EXTERNAL_VERIFY,
                    "/api/session/password-recovery/complete" -> policy.accountRecoveryPeer();
            case "/api/session/mfa/setup", "/api/session/mfa/enroll", MFA_VERIFY -> policy.secondFactorPeer();
            case "/oauth2/token" -> policy.tokenPeer();
            case "/oauth2/introspect" -> policy.introspectionPeer();
            case "/oauth2/revoke" -> policy.revocationPeer();
            default -> 0;
        };
    }

    private static String navigationLocation(HttpServletRequest request, String path) {
        if (!NAVIGATION_MODE.equals(request.getHeader(FETCH_MODE_HEADER))) {
            return null;
        }
        return switch (path) {
            case LOGIN -> "/login?rate_limited";
            case EXTERNAL_SIGNUP, EXTERNAL_RESEND, EXTERNAL_VERIFY -> "/register/external?error=rate_limited";
            case MFA_VERIFY ->
                "recovery".equals(request.getParameter("method"))
                        ? "/auth/mfa?error=rate_limited&method=recovery"
                        : "/auth/mfa?error=rate_limited";
            default -> null;
        };
    }

    private static String peerBucket(String path) {
        return switch (path) {
            case EXTERNAL_RESEND, EXTERNAL_VERIFY -> EXTERNAL_SIGNUP;
            default -> path;
        };
    }

    private static String loginKey(String username) {
        if (username == null || username.length() > MAX_USERNAME_LENGTH) {
            return "invalid";
        }
        return username.toLowerCase(Locale.ROOT);
    }
}
