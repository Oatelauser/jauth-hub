package io.github.oatelauser.jauthhub;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.List;
import java.util.regex.Pattern;

record RestoreReview(String restoreId, String snapshotRef, String reviewRef) {

    private static final String POSIX = "posix";
    private static final Pattern RESTORE_ID = Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final Pattern REFERENCE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:/-]{0,119}");
    private static final List<String> REQUIRED_REVIEWS = List.of(
            "accountsReconciled",
            "credentialsReconciled",
            "identitiesAndCertificatesReconciled",
            "clientsAndScopesReconciled",
            "signingReconciled");

    RestoreReview {
        if (restoreId == null || !RESTORE_ID.matcher(restoreId).matches()) {
            throw new IllegalArgumentException("Restore review requires the UUID produced by restore prepare");
        }
        requireReference(snapshotRef);
        requireReference(reviewRef);
    }

    static RestoreReview read(Path file) {
        try {
            requireProtectedFile(file);
            var review = LocalAccountImport.readFile(file);
            for (String required : REQUIRED_REVIEWS) {
                if (!Boolean.parseBoolean(review.getProperty(required))) {
                    throw new IllegalStateException("Restore review is incomplete: " + required);
                }
            }
            return new RestoreReview(
                    review.getProperty("restoreId"),
                    review.getProperty("snapshotRef"),
                    review.getProperty("reviewRef"));
        } catch (IOException exception) {
            throw new IllegalStateException("Could not read the restore review file", exception);
        }
    }

    static void requireReference(String value) {
        if (value == null || !REFERENCE.matcher(value).matches()) {
            throw new IllegalArgumentException("Restore requires a non-secret snapshot and review reference");
        }
    }

    private static void requireProtectedFile(Path file) throws IOException {
        if (!file.getFileSystem().supportedFileAttributeViews().contains(POSIX)) {
            return;
        }
        var mode = Files.getPosixFilePermissions(file);
        if (mode.contains(PosixFilePermission.GROUP_WRITE) || mode.contains(PosixFilePermission.OTHERS_WRITE)) {
            throw new IllegalStateException("Restore review file must restrict group and other writes");
        }
    }
}
