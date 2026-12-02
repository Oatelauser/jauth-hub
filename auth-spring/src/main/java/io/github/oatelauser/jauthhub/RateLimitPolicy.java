package io.github.oatelauser.jauthhub;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/** Maximum requests per key per minute. */
@Validated
@ConfigurationProperties("jauth.rate-limit")
record RateLimitPolicy(
        @DefaultValue("60") @Min(1) int loginPeer,
        @DefaultValue("12") @Min(1) int loginAccountPeer,
        @DefaultValue("30") @Min(1) int accountRecoveryPeer,
        @DefaultValue("120") @Min(1) int secondFactorPeer,
        @DefaultValue("1200") @Min(1) int tokenPeer,
        @DefaultValue("600") @Min(1) int tokenClient,
        @DefaultValue("12000") @Min(1) int introspectionPeer,
        @DefaultValue("6000") @Min(1) int introspectionClient,
        @DefaultValue("1200") @Min(1) int revocationPeer,
        @DefaultValue("600") @Min(1) int revocationClient) {}
