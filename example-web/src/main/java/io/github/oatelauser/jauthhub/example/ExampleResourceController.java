package io.github.oatelauser.jauthhub.example;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ExampleResourceController {

    static final String PROFILE_PATH = "/resource/profile";

    @GetMapping(PROFILE_PATH)
    Profile profile(@AuthenticationPrincipal OAuth2AuthenticatedPrincipal principal) {
        return new Profile(principal.getAttribute(JwtClaimNames.SUB));
    }

    record Profile(String subject) {}
}
