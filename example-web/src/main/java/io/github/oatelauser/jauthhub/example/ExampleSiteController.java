package io.github.oatelauser.jauthhub.example;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Controller
final class ExampleSiteController {

    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");
    private static final String REAUTHORIZE = "reauthorize";
    private static final String RENEWAL_UNCONFIRMED = "renewal-unconfirmed";

    private final ExampleAuthorizedClients clients;
    private final RestClient resources;
    private final URI profileUri;

    ExampleSiteController(ExampleAuthorizedClients clients, @Value("${example.api-origin}") URI apiOrigin) {
        this.clients = clients;
        this.profileUri = resourceOrigin(apiOrigin).resolve(ExampleResourceController.PROFILE_PATH);
        this.resources =
                RestClient.builder().requestFactory(new ExampleHttpTransport()).build();
    }

    @GetMapping("/")
    String index(
            OAuth2AuthenticationToken authentication,
            @RequestParam(required = false) String error,
            @RequestParam(required = false) String status,
            Model model) {
        if (authentication != null) {
            return "redirect:/dashboard";
        }
        model.addAttribute("loginFailed", error != null);
        model.addAttribute("reauthorize", REAUTHORIZE.equals(status));
        model.addAttribute("renewalUnconfirmed", RENEWAL_UNCONFIRMED.equals(status));
        return "home";
    }

    @GetMapping("/dashboard")
    String dashboard(
            OAuth2AuthenticationToken authentication,
            @AuthenticationPrincipal OidcUser user,
            HttpServletRequest request,
            HttpServletResponse response,
            Model model) {
        var access = clients.access(authentication, request, response);
        if (access.client() == null) {
            String status = access.status() == ExampleAuthorizedClients.Status.RENEWAL_UNCONFIRMED
                    ? RENEWAL_UNCONFIRMED
                    : REAUTHORIZE;
            return "redirect:/?status=" + status;
        }
        String subject = user.getSubject();
        ProfileStatus status = readProfile(access.client(), subject);
        model.addAttribute("profileStatus", status.name());
        if (status == ProfileStatus.READY) {
            model.addAttribute("subject", subject);
        }
        return "dashboard";
    }

    private ProfileStatus readProfile(OAuth2AuthorizedClient client, String subject) {
        try {
            var profile = resources
                    .get()
                    .uri(profileUri)
                    .headers(headers ->
                            headers.setBearerAuth(client.getAccessToken().getTokenValue()))
                    .retrieve()
                    .body(ExampleResourceController.Profile.class);
            return profile != null && subject.equals(profile.subject())
                    ? ProfileStatus.READY
                    : ProfileStatus.UNAVAILABLE;
        } catch (HttpClientErrorException.Unauthorized invalidGrant) {
            return ProfileStatus.REAUTHORIZE;
        } catch (HttpClientErrorException.Forbidden insufficientScope) {
            return ProfileStatus.MISSING_SCOPE;
        } catch (RestClientException unavailable) {
            return ProfileStatus.UNAVAILABLE;
        }
    }

    private static URI resourceOrigin(URI origin) {
        boolean tls = "https".equals(origin.getScheme());
        String host = origin.getHost();
        boolean local = "http".equals(origin.getScheme()) && host != null && LOOPBACK_HOSTS.contains(host);
        if (host == null
                || !(tls || local)
                || origin.getRawUserInfo() != null
                || origin.getRawQuery() != null
                || origin.getRawFragment() != null
                || !origin.getRawPath().isEmpty()
                || origin.getPort() == 0
                || origin.getPort() > 65535) {
            throw new IllegalArgumentException("example.api-origin must be an HTTPS origin or a loopback HTTP origin");
        }
        return origin;
    }

    private enum ProfileStatus {
        /** The resource confirmed the signed-in subject. */
        READY,
        /** The original grant must be renewed through user interaction. */
        REAUTHORIZE,
        /** The application was not granted the profile scope. */
        MISSING_SCOPE,
        /** The resource could not make or deliver an authorization decision. */
        UNAVAILABLE
    }
}
