package io.github.oatelauser.jauthhub.example;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Controller
final class ExampleSiteController {

    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    private final OAuth2AuthorizedClientRepository clients;
    private final RestClient resources;
    private final URI profileUri;

    ExampleSiteController(OAuth2AuthorizedClientRepository clients, @Value("${example.api-origin}") URI apiOrigin) {
        this.clients = clients;
        this.profileUri = resourceOrigin(apiOrigin).resolve(ExampleResourceController.PROFILE_PATH);
        this.resources =
                RestClient.builder().requestFactory(new ExampleHttpTransport()).build();
    }

    @GetMapping("/")
    String index(OAuth2AuthenticationToken authentication, @RequestParam(required = false) String error, Model model) {
        model.addAttribute("loginFailed", error != null);
        if (authentication != null) {
            return "redirect:/dashboard";
        }
        return "home";
    }

    @GetMapping("/dashboard")
    String dashboard(
            OAuth2AuthenticationToken authentication,
            @AuthenticationPrincipal OidcUser user,
            HttpServletRequest request,
            Model model) {
        OAuth2AuthorizedClient client = clients.loadAuthorizedClient(
                authentication.getAuthorizedClientRegistrationId(), authentication, request);
        if (client == null) {
            request.getSession().invalidate();
            return "redirect:/";
        }
        model.addAttribute("apiReady", canReadProfile(client, user.getSubject()));
        model.addAttribute("subject", user.getSubject());
        return "dashboard";
    }

    private boolean canReadProfile(OAuth2AuthorizedClient client, String subject) {
        try {
            var profile = resources
                    .get()
                    .uri(profileUri)
                    .headers(headers ->
                            headers.setBearerAuth(client.getAccessToken().getTokenValue()))
                    .retrieve()
                    .body(ExampleResourceController.Profile.class);
            return profile != null && subject.equals(profile.subject());
        } catch (RestClientException unavailable) {
            // A failed downstream call never turns into a successful demo response.
            return false;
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
}
