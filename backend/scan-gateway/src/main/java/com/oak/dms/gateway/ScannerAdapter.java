package com.oak.dms.gateway;

import java.util.Map;

/** One physical scanner, however it is driven. At most one scan runs on an adapter at a time. */
public interface ScannerAdapter {
    String deviceKey();

    String label();

    /** escl, sane, wia or twain. */
    String adapterType();

    /** Address or driver name; whatever identifies the device locally. Never contains credentials. */
    default String deviceRef() {
        return deviceKey();
    }

    /** resolutions, colorModes, sources, duplex - what the DMS offers the user. */
    Map<String, Object> capabilities();

    /** Connection check: reach the device and read what it can do. Never scans, never throws. */
    default Probe probe() {
        return capabilities().isEmpty()
                ? Probe.failed("SCANNER_UNREACHABLE", "The scanner did not answer.")
                : Probe.verified("The scanner answered.");
    }

    /**
     * Scans all pages into one PDF. Must poll {@code cancel} regularly and call {@code lease.renew()} between pages.
     * A scan that did not finish cleanly must come back as a failure or cancellation, never as a partial success.
     */
    ScanOutcome scan(ScanSettings settings, CancelSignal cancel, LeaseRenewer lease);
}
