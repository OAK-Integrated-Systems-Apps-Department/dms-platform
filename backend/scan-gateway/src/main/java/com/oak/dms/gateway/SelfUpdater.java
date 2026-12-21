package com.oak.dms.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/**
 * Keeps an installed Windows gateway up to date. Every few hours it asks the DMS it is paired with for its newest
 * installer; when that is a higher version it downloads it (over the same authenticated channel), checks the size and
 * SHA-256 the DMS announced, waits until no scan is running, and installs it silently for the current user (the .msi
 * upgrades in place and keeps the pairing). A small hidden script then starts the gateway again.
 *
 * Only an installed gateway updates itself (the packaged app sets {@code jpackage.app-path}); a gateway run from a jar,
 * on Linux/macOS, or with {@code auto.update=false} never does. The DMS is the same party that already tells this
 * gateway which scans to run, and it only offers files that match the checksum in its own verified manifest.
 */
final class SelfUpdater {
    private static final Logger log = LoggerFactory.getLogger(SelfUpdater.class);

    private final DmsClient client;
    private final BooleanSupplier idle;
    private final Path workDir;

    SelfUpdater(DmsClient client, BooleanSupplier idle, Path workDir) {
        this.client = client;
        this.idle = idle;
        this.workDir = workDir;
    }

    /** True for an installed Windows app whose settings allow updating. */
    static boolean enabled(GatewayConfig config) {
        String app = System.getProperty("jpackage.app-path");
        return config.autoUpdate && AppSupport.isWindows() && app != null && !app.isBlank() && AppSupport.version() != null;
    }

    /** {@code 0.0.10} is newer than {@code 0.0.9}; a suffix such as {@code -rc1} is ignored. Unreadable versions are never newer. */
    static boolean isNewer(String offered, String current) {
        int[] a = parts(offered);
        int[] b = parts(current);
        if (a == null || b == null) {
            return false;
        }
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length ? a[i] : 0;
            int y = i < b.length ? b[i] : 0;
            if (x != y) {
                return x > y;
            }
        }
        return false;
    }

    private static int[] parts(String v) {
        if (v == null) {
            return null;
        }
        String core = v.strip().replaceAll("[^0-9.].*$", "");
        if (core.isBlank() || !core.matches("\\d+(\\.\\d+){0,3}")) {
            return null;
        }
        String[] s = core.split("\\.");
        int[] out = new int[s.length];
        for (int i = 0; i < s.length; i++) {
            try {
                out[i] = Integer.parseInt(s[i]);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return out;
    }

    /** One check; installs and restarts when a newer version is offered and nothing is being scanned. */
    void checkOnce() {
        if (client.isBlocked()) {
            return;
        }
        Optional<DmsClient.UpdateOffer> offer = client.latestInstaller("windows", "x64");
        if (offer.isEmpty() || !isNewer(offer.get().version(), AppSupport.version())) {
            return;
        }
        if (!idle.getAsBoolean()) {
            log.info("A newer gateway ({}) is available; waiting until the current scan has finished.", offer.get().version());
            return;
        }
        DmsClient.UpdateOffer o = offer.get();
        log.info("Updating the gateway from {} to {}", AppSupport.version(), o.version());
        try {
            Files.createDirectories(workDir);
            Path msi = workDir.resolve("DMS-Gateway-" + o.version().replaceAll("[^0-9A-Za-z._-]", "") + "-windows.msi");
            Files.deleteIfExists(msi);
            if (!client.downloadInstaller(o.id(), msi) || !matches(msi, o)) {
                Files.deleteIfExists(msi);
                log.warn("The gateway update was not installed: the download did not match what the DMS announced.");
                return;
            }
            if (!idle.getAsBoolean()) { // a scan started while the file downloaded
                log.info("A scan started during the download; the update will be installed at the next check.");
                return;
            }
            start(msi);
        } catch (IOException e) {
            log.warn("The gateway update could not be prepared: {}", e.getClass().getSimpleName());
        }
    }

    static boolean matches(Path file, DmsClient.UpdateOffer o) throws IOException {
        if (o.size() >= 0 && Files.size(file) != o.size()) {
            return false;
        }
        return sha256(file).equalsIgnoreCase(o.sha256());
    }

    static String sha256(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) {
                md.update(buf, 0, n);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Runs the installer without any window and then starts the gateway again. The installer stops this process while it
     * replaces the files, so the work is done by a separate hidden script (wscript) that outlives it.
     */
    private void start(Path msi) throws IOException {
        String current = System.getProperty("jpackage.app-path");
        String local = System.getenv("LOCALAPPDATA");
        String renamed = local == null ? "" : Path.of(local, "iDocs Gateway", "iDocs Gateway.exe").toString();
        Path script = workDir.resolve("update.vbs");
        String vbs = "Set sh = CreateObject(\"WScript.Shell\")\r\n"
                + "Set fso = CreateObject(\"Scripting.FileSystemObject\")\r\n"
                + "sh.Run \"msiexec /i \"\"" + msi + "\"\" /qn /norestart\", 0, True\r\n"
                + "exe = \"" + renamed + "\"\r\n"
                + "If exe = \"\" Or Not fso.FileExists(exe) Then exe = \"" + current + "\"\r\n"
                + "If fso.FileExists(exe) Then sh.Run \"\"\"\" & exe & \"\"\" --background\", 0, False\r\n"
                + "On Error Resume Next\r\nfso.DeleteFile \"" + msi + "\", True\r\n";
        Files.writeString(script, vbs, StandardCharsets.UTF_8);
        new ProcessBuilder("wscript.exe", "//B", "//nologo", script.toString()).start();
    }
}
