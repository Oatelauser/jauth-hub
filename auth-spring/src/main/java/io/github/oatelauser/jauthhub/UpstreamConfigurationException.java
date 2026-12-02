package io.github.oatelauser.jauthhub;

final class UpstreamConfigurationException extends RuntimeException {

    private static final long serialVersionUID = 1L;
    private final Reason reason;

    UpstreamConfigurationException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    Reason reason() {
        return reason;
    }

    enum Reason {
        /** The actor is not an enabled administrator. */
        FORBIDDEN,
        /** The provider is not registered in the database. */
        NOT_FOUND,
        /** The provider already exists or was modified concurrently. */
        CONFLICT,
        /** The supplied provider fields are incomplete or invalid. */
        INVALID_INPUT,
        /** Deployment has not approved the issuer or endpoint. */
        ISSUER_NOT_ALLOWED,
        /** The approved discovery service did not respond successfully. */
        DISCOVERY_UNAVAILABLE,
        /** Metadata does not describe the approved issuer and protocol. */
        DISCOVERY_INVALID,
        /** The local credential key is missing or the ciphertext cannot be opened. */
        CREDENTIALS_UNAVAILABLE
    }
}
