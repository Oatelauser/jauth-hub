package io.github.oatelauser.jauthhub;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Pattern;

final class AccountFields {

    private static final int PASSWORD_MIN_CHARACTERS = 12;
    private static final int BCRYPT_MAX_BYTES = 72;
    private static final int MAX_EMAIL_LENGTH = 254;
    private static final String DOMAIN_HYPHEN = "-";
    private static final Pattern USERNAME = Pattern.compile("[a-zA-Z0-9_.-]{1,96}");
    private static final Pattern EMAIL_LOCAL_PART = Pattern.compile("[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]{1,64}");
    private static final Pattern EMAIL_DOMAIN_SEPARATOR = Pattern.compile("\\.");
    private static final Pattern EMAIL_DOMAIN_LABEL = Pattern.compile("[A-Za-z0-9-]{1,63}");

    private AccountFields() {}

    static boolean validUsername(String username) {
        return username != null && USERNAME.matcher(username).matches();
    }

    static boolean validPassword(String password) {
        return matchesBcryptLength(password)
                && password.codePointCount(0, password.length()) >= PASSWORD_MIN_CHARACTERS;
    }

    static boolean matchesBcryptLength(String password) {
        return password != null
                && password.length() <= BCRYPT_MAX_BYTES
                && password.getBytes(StandardCharsets.UTF_8).length <= BCRYPT_MAX_BYTES;
    }

    static String verifiedEmail(String email) {
        return validEmail(email) ? email.toLowerCase(Locale.ROOT) : null;
    }

    static boolean requiresVerifiedEmail(String mailPolicy) {
        return switch (mailPolicy) {
            case "verified-email" -> true;
            case "no-mail" -> false;
            default ->
                throw new IllegalArgumentException("JAUTH_ACCOUNT_MAIL_POLICY must be verified-email or no-mail");
        };
    }

    private static boolean validEmail(String email) {
        if (email == null || email.length() > MAX_EMAIL_LENGTH) {
            return false;
        }
        int separator = email.indexOf('@');
        if (separator < 1
                || !EMAIL_LOCAL_PART.matcher(email.substring(0, separator)).matches()) {
            return false;
        }
        String[] labels = EMAIL_DOMAIN_SEPARATOR.split(email.substring(separator + 1), -1);
        return labels.length > 1 && Arrays.stream(labels).allMatch(AccountFields::validDomainLabel);
    }

    private static boolean validDomainLabel(String label) {
        return EMAIL_DOMAIN_LABEL.matcher(label).matches()
                && !label.startsWith(DOMAIN_HYPHEN)
                && !label.endsWith(DOMAIN_HYPHEN);
    }
}
