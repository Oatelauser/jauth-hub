package io.github.oatelauser.jauthhub;

final class ClientRegistryException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    enum Reason {
        /** The actor's current account state does not permit the operation. */
        FORBIDDEN,
        /** A client outside the actor's management boundary is also hidden. */
        NOT_FOUND,
        /** The display label is missing, oversized or contains a control character. */
        INVALID_NAME,
        /** At least one exact callback falls outside the deployment's URI policy. */
        INVALID_REDIRECTS,
        /** The set of requested scopes is unavailable for the selected audience. */
        INVALID_SCOPES,
        /** The audience is unavailable or reserved for the authorization server. */
        INVALID_RESOURCE,
        /** The scope identifier or description is invalid. */
        INVALID_SCOPE,
        /** A resource or scope identifier is already registered. */
        CONFLICT,
        /** The actor already owns the configured maximum number of clients. */
        QUOTA_EXCEEDED,
        /** The requested operation requires a confidential client's credential. */
        SECRET_UNAVAILABLE,
        /** Previous credentials remain valid during an earlier routine rotation. */
        ROTATION_IN_PROGRESS
    }

    private final Reason reason;

    ClientRegistryException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    Reason reason() {
        return reason;
    }
}
