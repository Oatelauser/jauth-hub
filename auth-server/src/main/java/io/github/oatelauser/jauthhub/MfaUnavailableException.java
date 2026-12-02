package io.github.oatelauser.jauthhub;

import java.io.Serial;

final class MfaUnavailableException extends IllegalStateException {

    @Serial
    private static final long serialVersionUID = 1L;

    MfaUnavailableException(String message) {
        super(message);
    }
}
