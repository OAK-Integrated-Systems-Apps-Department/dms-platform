package com.oak.dms.gateway;

import java.util.Map;

/** What the user asked for, as snapshotted on the job. */
public record ScanSettings(int resolution, String colorMode, String source, boolean duplex, boolean multiPage) {

    public ScanSettings(int resolution, String colorMode, String source, boolean duplex) {
        this(resolution, colorMode, source, duplex, false);
    }

    public static ScanSettings from(Map<String, Object> m) {
        int res = 300;
        if (m != null && m.get("resolution") instanceof Number n) {
            res = n.intValue();
        } else if (m != null && m.get("resolution") != null) {
            res = Integer.parseInt(String.valueOf(m.get("resolution")).trim());
        }
        String color = m == null || m.get("colorMode") == null ? "color" : String.valueOf(m.get("colorMode"));
        String source = m == null || m.get("source") == null ? "platen" : String.valueOf(m.get("source"));
        boolean duplex = m != null && m.get("duplex") != null && Boolean.parseBoolean(String.valueOf(m.get("duplex")));
        boolean multiPage = m != null && m.get("multiPage") != null && Boolean.parseBoolean(String.valueOf(m.get("multiPage")));
        return new ScanSettings(res, color, source, duplex, multiPage);
    }
}
