package io.github.oatelauser.jauthhub;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

final class TotpCodes {

    static final int SECRET_BYTES = 20;
    static final int STEP_SECONDS = 30;
    static final int DIGITS = 6;
    private static final int CODE_MODULUS = 1_000_000;
    private static final int LOW_NIBBLE = 0x0f;
    private static final int POSITIVE_INT_MASK = 0x7fffffff;
    private static final int BASE32_SYMBOL_BITS = 5;
    private static final int BASE32_SYMBOL_MASK = 31;
    private static final String AUTHENTICATOR_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final String MAC_ALGORITHM = "HmacSHA1";
    private static final Pattern CODE = Pattern.compile("[0-9]{6}");

    private TotpCodes() {}

    static OptionalLong matchingStep(byte[] secret, String code, Instant now) {
        if (code == null || !CODE.matcher(code).matches()) {
            return OptionalLong.empty();
        }
        byte[] supplied = code.getBytes(StandardCharsets.US_ASCII);
        long current = Math.floorDiv(now.getEpochSecond(), STEP_SECONDS);
        long first = Math.max(0, current - 1);
        // Prefer the newest step if adjacent counters happen to give the same six digits.
        for (long candidate = current + 1; candidate >= first; candidate--) {
            if (MessageDigest.isEqual(supplied, forStep(secret, candidate).getBytes(StandardCharsets.US_ASCII))) {
                return OptionalLong.of(candidate);
            }
        }
        return OptionalLong.empty();
    }

    static String forStep(byte[] secret, long step) {
        byte[] digest = calculateMac(secret, step);
        int offset = digest[digest.length - 1] & LOW_NIBBLE;
        int binary = ByteBuffer.wrap(digest).getInt(offset) & POSITIVE_INT_MASK;
        return String.format(Locale.ROOT, "%06d", binary % CODE_MODULUS);
    }

    static String authenticatorSecret(byte[] secret) {
        // Generated seeds are exactly 160 bits, so this encoding has no partial symbol or padding.
        int symbolCount = SECRET_BYTES * Byte.SIZE / BASE32_SYMBOL_BITS;
        var encoded = new StringBuilder(symbolCount);
        int buffer = 0;
        int buffered = 0;
        for (byte part : secret) {
            buffer = (buffer << Byte.SIZE) | Byte.toUnsignedInt(part);
            buffered += Byte.SIZE;
            while (buffered >= BASE32_SYMBOL_BITS) {
                buffered -= BASE32_SYMBOL_BITS;
                encoded.append(AUTHENTICATOR_ALPHABET.charAt((buffer >>> buffered) & BASE32_SYMBOL_MASK));
            }
        }
        return encoded.toString();
    }

    private static byte[] calculateMac(byte[] secret, long step) {
        try {
            var mac = Mac.getInstance(MAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret, MAC_ALGORITHM));
            return mac.doFinal(ByteBuffer.allocate(Long.BYTES).putLong(step).array());
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("TOTP is unavailable", ex);
        }
    }
}
