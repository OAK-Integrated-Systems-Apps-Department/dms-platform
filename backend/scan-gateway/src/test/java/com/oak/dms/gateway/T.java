package com.oak.dms.gateway;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.function.BooleanSupplier;

/** Test helpers. */
final class T {
    private T() {
    }

    static Properties props(Path spool, String dmsUrl) {
        Properties p = new Properties();
        p.setProperty("dms.url", dmsUrl);
        p.setProperty("dms.gateway.key", "dmsgw_testkey");
        p.setProperty("spool.dir", spool.toString());
        p.setProperty("poll.interval.seconds", "0.05");
        p.setProperty("heartbeat.interval.seconds", "1");
        p.setProperty("lease.renew.seconds", "0.2");
        p.setProperty("upload.retry.base.seconds", "0.05");
        p.setProperty("upload.retry.max.seconds", "0.2");
        p.setProperty("upload.timeout.seconds", "5");
        p.setProperty("http.request.timeout.seconds", "5");
        p.setProperty("unauthorized.backoff.seconds", "0.3");
        return p;
    }

    static GatewayConfig config(Properties p) {
        return new GatewayConfig(p, Map.of());
    }

    static byte[] pdf(String tag) {
        return ("%PDF-1.4\n1 0 obj\n<< /Tag (" + tag + ") >>\nendobj\ntrailer\n<< >>\n%%EOF\n").getBytes(StandardCharsets.ISO_8859_1);
    }

    static void await(String what, BooleanSupplier cond) throws InterruptedException {
        long end = System.currentTimeMillis() + 10_000;
        while (!cond.getAsBoolean()) {
            if (System.currentTimeMillis() > end) {
                throw new AssertionError("Timed out waiting for: " + what);
            }
            Thread.sleep(20);
        }
    }

    static long files(Path dir, String suffix) {
        try (var s = java.nio.file.Files.list(dir)) {
            return s.filter(p -> p.getFileName().toString().endsWith(suffix)).count();
        } catch (java.io.IOException e) {
            return -1;
        }
    }
}
