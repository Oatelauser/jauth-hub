package io.github.oatelauser.jauthhub;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

final class BrowserAuthorizationJourney {

    static final String AUTHORIZE_PATH = "/oauth2/authorize";
    static final String CONSENT_PATH = "/oauth/consent";
    static final String LOGIN_PATH = "/login";
    private static final String QUERY_SEPARATOR = "?";
    private static final String CONTINUE = "jauth_continue";

    private static final String PREFIX = BrowserAuthorizationJourney.class.getName() + ".";
    private static final String DEADLINE = PREFIX + "DEADLINE";
    private static final String RETURN_QUERY = PREFIX + "RETURN_QUERY";
    private static final String RESUME_QUERY = PREFIX + "RESUME_QUERY";
    private static final String CONSENT_STATE = PREFIX + "CONSENT_STATE";
    private static final Duration INTERACTION_LIFETIME = Duration.ofMinutes(10);

    private BrowserAuthorizationJourney() {}

    static PathPatternRequestMatcher matcher(HttpMethod method) {
        return PathPatternRequestMatcher.withDefaults().matcher(method, AUTHORIZE_PATH);
    }

    static HttpServletRequest prepareRequest(HttpServletRequest request) {
        HttpSession session = request.getSession(true);
        Object resuming = session.getAttribute(RESUME_QUERY);
        session.removeAttribute(RESUME_QUERY);
        session.removeAttribute(CONSENT_STATE);
        if (CONTINUE.equals(request.getQueryString())) {
            return resuming instanceof PendingAuthorization pending && isLive(session) ? pending.replay(request) : null;
        }
        session.removeAttribute(RETURN_QUERY);
        session.setAttribute(DEADLINE, Instant.now().plus(INTERACTION_LIFETIME));
        return request;
    }

    static void requireLogin(HttpServletRequest request, HttpServletResponse response) {
        var pending = new PendingAuthorization(request.getQueryString(), new HashMap<>(request.getParameterMap()));
        request.getSession(true).setAttribute(RETURN_QUERY, pending);
        redirect(response, Page.LOGIN);
    }

    static void finishLogin(HttpServletRequest request, HttpServletResponse response) {
        HttpSession session = request.getSession(false);
        if (session == null || !(session.getAttribute(RETURN_QUERY) instanceof PendingAuthorization pending)) {
            redirect(response, Page.AUTHENTICATED);
            return;
        }
        session.removeAttribute(RETURN_QUERY);
        if (!isLive(session)) {
            redirect(response, Page.EXPIRED);
            return;
        }
        session.setAttribute(RESUME_QUERY, pending);
        redirect(response, Page.RESUME);
    }

    static void rememberConsent(HttpServletRequest request, String redirect, AuthServerProperties properties) {
        String consentUri = properties.issuer() + CONSENT_PATH;
        if (!redirect.startsWith(consentUri + QUERY_SEPARATOR)) {
            return;
        }
        String state = UriComponentsBuilder.fromUriString(redirect)
                .build()
                .getQueryParams()
                .getFirst("state");
        HttpSession session = request.getSession(false);
        if (state != null && isLive(session)) {
            session.setAttribute(CONSENT_STATE, UriUtils.decode(state, StandardCharsets.UTF_8));
        }
    }

    static boolean permitsConsent(HttpServletRequest request, String state) {
        HttpSession session = request.getSession(false);
        return isLive(session) && state != null && state.equals(session.getAttribute(CONSENT_STATE));
    }

    static void redirect(HttpServletResponse response, Page page) {
        // These paths stay on the login and authorization origin seen by the browser.
        response.setStatus(HttpServletResponse.SC_SEE_OTHER);
        switch (page) {
            case LOGIN -> response.setHeader(HttpHeaders.LOCATION, LOGIN_PATH);
            case AUTHENTICATED -> response.setHeader(HttpHeaders.LOCATION, LOGIN_PATH + "?authenticated");
            case EXPIRED -> response.setHeader(HttpHeaders.LOCATION, LOGIN_PATH + "?expired");
            case ERROR -> response.setHeader(HttpHeaders.LOCATION, LOGIN_PATH + "?error");
            case RESUME -> response.setHeader(HttpHeaders.LOCATION, AUTHORIZE_PATH + QUERY_SEPARATOR + CONTINUE);
            default -> throw new IllegalStateException("Unknown browser redirect");
        }
    }

    private static boolean isLive(HttpSession session) {
        return session != null
                && session.getAttribute(DEADLINE) instanceof Instant deadline
                && Instant.now().isBefore(deadline);
    }

    enum Page {
        /** Displays the interactive login form. */
        LOGIN,
        /** Confirms a login initiated without an OAuth request. */
        AUTHENTICATED,
        /** Restarts a browser interaction after its original deadline. */
        EXPIRED,
        /** Keeps the login form available after a generic credential failure. */
        ERROR,
        /** Replays the pending request from server-side session state. */
        RESUME
    }

    // The redirect only carries a fixed continuation marker. Spring processes the original parameters in-session.
    private record PendingAuthorization(String query, HashMap<String, String[]> parameters) implements Serializable {
        private static final long serialVersionUID = 1L;

        HttpServletRequest replay(HttpServletRequest request) {
            return new HttpServletRequestWrapper(request) {
                @Override
                public String getQueryString() {
                    return query;
                }

                @Override
                public String getParameter(String name) {
                    String[] values = getParameterValues(name);
                    return values == null || values.length == 0 ? null : values[0];
                }

                @Override
                public String[] getParameterValues(String name) {
                    return parameters.get(name);
                }

                @Override
                public Enumeration<String> getParameterNames() {
                    return Collections.enumeration(parameters.keySet());
                }

                @Override
                public Map<String, String[]> getParameterMap() {
                    return Collections.unmodifiableMap(parameters);
                }
            };
        }
    }
}
