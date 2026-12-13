package com.oak.dms.scanintake;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * A gateway's credential: 32 random bytes, shown once at registration. Only its SHA-256 is stored, so a database
 * leak yields no working key; the lookup is by that hash, so there is no secret-dependent comparison to time.
 */
final class GatewayCredentials {

    static final String PREFIX = "dmsgw_";
    private static final SecureRandom RANDOM = new SecureRandom();

    private GatewayCredentials() {
    }

    /** @param key the full credential (given to the operator once); @param hash what is stored */
    record Issued(String key, String hash, String prefix) {
    }

    static Issued issue() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String key = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return new Issued(key, hash(key), key.substring(0, 12));
    }

    static String hash(String key) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
