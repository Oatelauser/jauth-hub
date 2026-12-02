package io.github.oatelauser.jauthhub;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
final class BrandingController {

    private static final String PATH = "/api/session/branding";
    private static final String LOGO_PATH = PATH + "/logo";
    private static final int MAX_NAME_LENGTH = 80;
    private static final int MAX_LOGO_BYTES = 512 * 1024;
    private static final int IMAGE_HEADER_BYTES = 12;
    private static final String PNG_SIGNATURE = "89504e470d0a1a0a";
    private static final String JPEG_SIGNATURE = "ffd8ff";
    private static final String RIFF_CONTAINER = "52494646";
    private static final String WEBP_SIGNATURE = "57454250";
    private static final Pattern HEX_COLOR = Pattern.compile("#[0-9a-fA-F]{6}");
    private static final MediaType WEBP = MediaType.parseMediaType("image/webp");

    private final Brand brand;
    private final Logo logo;

    BrandingController(
            @Value("${JAUTH_BRAND_NAME:${jauth.brand.name:JAuth Hub}}") String name,
            @Value("${JAUTH_BRAND_ACCENT:${jauth.brand.accent:}}") String accent,
            @Value("${JAUTH_BRAND_LOGO_FILE:${jauth.brand.logo-file:}}") String file) {
        this.logo = file.isBlank() ? null : loadLogo(Path.of(file.strip()));
        this.brand = new Brand(validName(name), validAccent(accent), logo == null ? null : LOGO_PATH);
    }

    @GetMapping(PATH)
    ResponseEntity<Brand> branding() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(brand);
    }

    @GetMapping(LOGO_PATH)
    ResponseEntity<Resource> logo() {
        if (logo == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .contentType(logo.type())
                .contentLength(logo.image().contentLength())
                .cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePublic())
                .body(logo.image());
    }

    private static String validName(String name) {
        String value = name.strip();
        if (value.isEmpty() || value.length() > MAX_NAME_LENGTH || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("JAUTH_BRAND_NAME must contain 1 to 80 visible characters");
        }
        return value;
    }

    private static String validAccent(String accent) {
        String value = accent.strip();
        if (value.isEmpty()) {
            return null;
        }
        if (!HEX_COLOR.matcher(value).matches()) {
            throw new IllegalArgumentException("JAUTH_BRAND_ACCENT must be a six-digit hexadecimal color");
        }
        return value.toLowerCase(Locale.ROOT);
    }

    private static Logo loadLogo(Path file) {
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("JAUTH_BRAND_LOGO_FILE must be a readable image file");
        }
        try (var input = Files.newInputStream(file)) {
            byte[] bytes = input.readNBytes(MAX_LOGO_BYTES + 1);
            if (bytes.length > MAX_LOGO_BYTES) {
                throw new IllegalArgumentException("Brand logo must be at most 512 KiB");
            }
            return new Logo(imageType(bytes), new ByteArrayResource(bytes));
        } catch (IOException exception) {
            throw new IllegalArgumentException("Could not read JAUTH_BRAND_LOGO_FILE", exception);
        }
    }

    private static MediaType imageType(byte[] content) {
        String header = HexFormat.of().formatHex(content, 0, Math.min(content.length, IMAGE_HEADER_BYTES));
        if (header.startsWith(PNG_SIGNATURE)) {
            return MediaType.IMAGE_PNG;
        }
        if (header.startsWith(JPEG_SIGNATURE)) {
            return MediaType.IMAGE_JPEG;
        }
        if (header.startsWith(RIFF_CONTAINER)
                && header.endsWith(WEBP_SIGNATURE)
                && content.length >= IMAGE_HEADER_BYTES) {
            return WEBP;
        }
        throw new IllegalArgumentException("Brand logo must be PNG, JPEG or WebP");
    }

    record Brand(String name, String accent, String logoPath) {}

    private record Logo(MediaType type, ByteArrayResource image) {}
}
