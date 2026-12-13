package com.oak.dms.gateway;

/**
 * The answer to "can this gateway talk to that scanner?" - a connection check, not a scan. The codes are what the DMS
 * Scanners page turns into advice: SCANNER_UNREACHABLE (nothing answered), PROTOCOL_INCOMPATIBLE (something answered but
 * it is not a scanner we can drive), DRIVER_MISSING (the helper this adapter needs is not installed on the gateway PC),
 * ADAPTER_UNAVAILABLE (this gateway has no adapter for that kind of device).
 */
public record Probe(boolean ok, String code, String message) {
    public static Probe verified(String message) {
        return new Probe(true, null, message);
    }

    public static Probe failed(String code, String message) {
        return new Probe(false, code, message);
    }
}
