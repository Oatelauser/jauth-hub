package io.github.oatelauser.jauthhub;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/session/registration")
final class LocalRegistrationController {

    private final LocalRegistration registration;

    LocalRegistrationController(LocalRegistration registration) {
        this.registration = registration;
    }

    @GetMapping
    ResponseEntity<LocalRegistration.Settings> settings() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(registration.settings());
    }

    @PostMapping(consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    ResponseEntity<Map<String, String>> register(
            @RequestParam(defaultValue = "") String username,
            @RequestParam(defaultValue = "") String password,
            @RequestParam(required = false) String email,
            HttpServletRequest request) {
        if (request.getQueryString() != null) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request");
        }
        return response(registration.register(username, password, email, browserId(request)));
    }

    @PostMapping(path = "/verify", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    ResponseEntity<Map<String, String>> verify(
            @RequestParam(required = false) String token, HttpServletRequest request) {
        if (request.getQueryString() != null) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request");
        }
        return response(registration.verify(token, browserId(request)));
    }

    private static String browserId(HttpServletRequest request) {
        var session = request.getSession(false);
        return session == null ? null : session.getId();
    }

    private static ResponseEntity<Map<String, String>> response(LocalRegistration.Outcome outcome) {
        return switch (outcome) {
            case CREATED -> result(HttpStatus.CREATED, "status", "created");
            case VERIFICATION_SENT -> result(HttpStatus.ACCEPTED, "status", "verification_sent");
            case CLOSED -> error(HttpStatus.FORBIDDEN, "signup_closed");
            case INVALID_USERNAME -> error(HttpStatus.BAD_REQUEST, "invalid_username");
            case INVALID_PASSWORD -> error(HttpStatus.BAD_REQUEST, "invalid_password");
            case INVALID_EMAIL -> error(HttpStatus.BAD_REQUEST, "invalid_email");
            case INVALID_VERIFICATION -> error(HttpStatus.BAD_REQUEST, "invalid_verification");
            case CONFLICT -> error(HttpStatus.CONFLICT, "account_conflict");
            case MAIL_UNAVAILABLE -> error(HttpStatus.SERVICE_UNAVAILABLE, "email_unavailable");
            default -> throw new IllegalStateException("Unknown registration result");
        };
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String code) {
        return result(status, "code", code);
    }

    private static ResponseEntity<Map<String, String>> result(HttpStatus code, String field, String value) {
        return ResponseEntity.status(code).cacheControl(CacheControl.noStore()).body(Map.of(field, value));
    }
}
