package io.github.oatelauser.jauthhub;

import java.io.Serializable;

record UpstreamIdentity(String providerId, String issuer, String subject, String verifiedEmail)
        implements Serializable {}
