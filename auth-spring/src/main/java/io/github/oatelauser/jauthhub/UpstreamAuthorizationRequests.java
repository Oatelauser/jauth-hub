package io.github.oatelauser.jauthhub;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizationRequestRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;

final class UpstreamAuthorizationRequests
        implements OAuth2AuthorizationRequestResolver, AuthorizationRequestRepository<OAuth2AuthorizationRequest> {

    private final DefaultOAuth2AuthorizationRequestResolver resolver;
    private final ClientRegistrationRepository registrations;
    private final HttpSessionOAuth2AuthorizationRequestRepository session =
            new HttpSessionOAuth2AuthorizationRequestRepository();
    private final UpstreamBrowserFlow flow;

    UpstreamAuthorizationRequests(ClientRegistrationRepository registrations, UpstreamBrowserFlow flow) {
        this.registrations = registrations;
        this.resolver =
                new DefaultOAuth2AuthorizationRequestResolver(registrations, UpstreamProviderConfiguration.START_PATH);
        this.resolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        this.flow = flow;
    }

    @Override
    public OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
        String startPrefix = request.getContextPath() + UpstreamProviderConfiguration.START_PATH + "/";
        String path = request.getRequestURI();
        return path.startsWith(startPrefix) ? resolve(request, path.substring(startPrefix.length())) : null;
    }

    @Override
    public OAuth2AuthorizationRequest resolve(HttpServletRequest request, String registrationId) {
        if (!UpstreamCatalog.knownId(registrationId)) {
            return null;
        }
        var registration = this.registrations.findByRegistrationId(registrationId);
        if (registration == null) {
            return null;
        }
        var authorization = this.resolver.resolve(request, registrationId);
        if (authorization == null) {
            return null;
        }
        long version = UpstreamRuntimeRegistry.versionOf(registration);
        if (!this.flow.begin(request, registrationId, authorization.getState(), version)) {
            return null;
        }
        return OAuth2AuthorizationRequest.from(authorization)
                .attributes(values -> values.put(UpstreamRuntimeRegistry.VERSION, version))
                .build();
    }

    @Override
    public OAuth2AuthorizationRequest loadAuthorizationRequest(HttpServletRequest request) {
        var authorization = this.session.loadAuthorizationRequest(request);
        if (authorization == null) {
            return null;
        }
        String provider = authorization.getAttribute(OAuth2ParameterNames.REGISTRATION_ID);
        String callbackPath = request.getContextPath() + UpstreamProviderConfiguration.CALLBACK_PATH + "/" + provider;
        if (!callbackPath.equals(request.getRequestURI())) {
            return null;
        }
        // Check the unexpired local intent before exchanging a code at the provider.
        return this.flow.canFinish(request, provider, authorization.getState()) ? authorization : null;
    }

    @Override
    public void saveAuthorizationRequest(
            OAuth2AuthorizationRequest authorization, HttpServletRequest request, HttpServletResponse response) {
        this.session.saveAuthorizationRequest(authorization, request, response);
    }

    @Override
    public OAuth2AuthorizationRequest removeAuthorizationRequest(
            HttpServletRequest request, HttpServletResponse response) {
        return loadAuthorizationRequest(request) == null
                ? null
                : this.session.removeAuthorizationRequest(request, response);
    }
}
