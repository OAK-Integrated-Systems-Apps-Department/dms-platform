package com.oak.dms.gateway;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Everything the gateway is told by its administrator. Parsed and validated once, at start-up. */
public final class GatewayConfig {

    public record EsclScanner(String name, String baseUrl) {
    }

    public record WatchSpec(String label, Path dir, Duration stableFor) {
    }

    public record UsbSpec(String id, String type, String label, String device, String commandTemplate, Duration timeout,
                          List<Integer> resolutions, List<String> colorModes, List<String> sources, boolean duplex,
                          String outputKind) {
    }

    public final String dmsUrl;
    public final String gatewayKey;
    public final Path spoolDir;
    public final long maxSpoolBytes;
    public final Duration retention;
    public final Duration pollInterval;
    public final Duration heartbeatInterval;
    public final Duration leaseRenewInterval;
    public final Duration connectTimeout;
    public final Duration requestTimeout;
    public final Duration uploadTimeout;
    public final Duration retryBase;
    public final Duration retryMax;
    public final Duration unauthorizedBackoff;
    public final Duration rescanInterval;
    public final Duration scanTimeout;
    public final boolean preferPdf;
    /** Whether an installed (Windows .msi) gateway installs a newer version its DMS offers; {@code auto.update=false} turns it off. */
    public final boolean autoUpdate;
    public final List<EsclScanner> esclScanners;
    public final List<UsbSpec> usbAdapters;
    public final List<WatchSpec> watches;

    public GatewayConfig(Properties p, Map<String, String> env) {
        String url = trim(p.getProperty("dms.url"));
        if (url == null) {
            throw new ConfigException("dms.url is required");
        }
        boolean allowInsecure = Boolean.parseBoolean(p.getProperty("dms.allow.insecure", "false"));
        this.dmsUrl = validateUrl(url, allowInsecure);
        String key = trim(env.get("DMS_GATEWAY_KEY"));
        if (key == null) {
            key = trim(p.getProperty("dms.gateway.key"));
        }
        if (key == null) {
            throw new ConfigException("The gateway key is required: set DMS_GATEWAY_KEY or dms.gateway.key");
        }
        this.gatewayKey = key;
        String spool = trim(p.getProperty("spool.dir"));
        if (spool == null) {
            throw new ConfigException("spool.dir is required");
        }
        this.spoolDir = Path.of(spool).toAbsolutePath().normalize();
        this.maxSpoolBytes = Long.parseLong(p.getProperty("max.spool.bytes", "2147483648").trim());
        this.retention = secs(p, "spool.retention.hours", 0, 3600);
        this.pollInterval = secs(p, "poll.interval.seconds", 2, 1);
        this.heartbeatInterval = secs(p, "heartbeat.interval.seconds", 30, 1);
        this.leaseRenewInterval = secs(p, "lease.renew.seconds", 20, 1);
        this.connectTimeout = secs(p, "http.connect.timeout.seconds", 10, 1);
        this.requestTimeout = secs(p, "http.request.timeout.seconds", 30, 1);
        this.uploadTimeout = secs(p, "upload.timeout.seconds", 300, 1);
        this.retryBase = secs(p, "upload.retry.base.seconds", 2, 1);
        this.retryMax = secs(p, "upload.retry.max.seconds", 300, 1);
        this.unauthorizedBackoff = secs(p, "unauthorized.backoff.seconds", 60, 1);
        this.rescanInterval = secs(p, "watch.rescan.seconds", 15, 1);
        this.scanTimeout = secs(p, "scan.timeout.seconds", 300, 1);
        this.preferPdf = Boolean.parseBoolean(p.getProperty("escl.prefer.pdf", "true"));
        this.autoUpdate = Boolean.parseBoolean(p.getProperty("auto.update", "true"));
        if (Boolean.parseBoolean(p.getProperty("escl.discovery", "false"))) {
            throw new ConfigException("escl.discovery is not supported in this version: list scanners in escl.scanners");
        }
        this.esclScanners = parseEscl(p.getProperty("escl.scanners"), allowInsecure);
        this.usbAdapters = parseUsb(p);
        this.watches = parseWatches(p);
    }

    public static GatewayConfig load(Path file, Map<String, String> env) throws IOException {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
        }
        return new GatewayConfig(p, env);
    }

    /** https is required unless the host is this machine, or the administrator explicitly opted out. */
    static String validateUrl(String url, boolean allowInsecure) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new ConfigException("dms.url is not a valid URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost();
        if (host == null || !(scheme.equals("https") || scheme.equals("http"))) {
            throw new ConfigException("dms.url must be an http(s) URL with a host");
        }
        if (scheme.equals("http") && !allowInsecure && !isLoopback(host)) {
            throw new ConfigException("dms.url must use https (plain http is only allowed for localhost or with dms.allow.insecure=true)");
        }
        return url.replaceAll("/+$", "");
    }

    private static boolean isLoopback(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        return h.equals("localhost") || h.equals("127.0.0.1") || h.equals("[::1]") || h.equals("::1");
    }

    private static List<EsclScanner> parseEscl(String raw, boolean allowInsecure) {
        List<EsclScanner> out = new ArrayList<>();
        if (trim(raw) == null) {
            return out;
        }
        for (String item : raw.split(",")) {
            String s = item.trim();
            if (s.isEmpty()) {
                continue;
            }
            int bar = s.indexOf('|');
            if (bar <= 0) {
                throw new ConfigException("escl.scanners entries must look like name|http://host:port/eSCL");
            }
            String name = s.substring(0, bar).trim();
            String base = s.substring(bar + 1).trim().replaceAll("/+$", "");
            URI uri = URI.create(base);
            if (uri.getHost() == null || uri.getScheme() == null || !uri.getScheme().matches("(?i)https?")) {
                throw new ConfigException("escl.scanners address for " + name + " is not an http(s) URL");
            }
            out.add(new EsclScanner(name, base));
        }
        return out;
    }

    private static List<UsbSpec> parseUsb(Properties p) {
        List<UsbSpec> out = new ArrayList<>();
        String ids = trim(p.getProperty("usb.adapters"));
        if (ids == null) {
            return out;
        }
        for (String raw : ids.split(",")) {
            String id = raw.trim();
            if (id.isEmpty()) {
                continue;
            }
            String pre = "usb." + id + ".";
            String type = req(p, pre + "type").toLowerCase(Locale.ROOT);
            if (!List.of("sane", "wia", "twain").contains(type)) {
                throw new ConfigException(pre + "type must be sane, wia or twain");
            }
            String kind = p.getProperty(pre + "output.kind", "pdf").trim().toLowerCase(Locale.ROOT);
            if (!kind.equals("pdf") && !kind.equals("jpeg-dir")) {
                throw new ConfigException(pre + "output.kind must be pdf or jpeg-dir");
            }
            out.add(new UsbSpec(id, type, p.getProperty(pre + "label", id).trim(), req(p, pre + "device"),
                    req(p, pre + "command"), secs(p, pre + "timeout.seconds", 300, 1),
                    ints(p.getProperty(pre + "resolutions", "300")), words(p.getProperty(pre + "colorModes", "gray,color")),
                    words(p.getProperty(pre + "sources", "platen")), Boolean.parseBoolean(p.getProperty(pre + "duplex", "false")),
                    kind));
        }
        return out;
    }

    private static List<WatchSpec> parseWatches(Properties p) {
        Pattern pat = Pattern.compile("^watch\\.(\\d+)\\.label$");
        TreeSet<Integer> ns = new TreeSet<>();
        for (String name : p.stringPropertyNames()) {
            Matcher m = pat.matcher(name);
            if (m.matches()) {
                ns.add(Integer.parseInt(m.group(1)));
            }
        }
        List<WatchSpec> out = new ArrayList<>();
        for (int n : ns) {
            String pre = "watch." + n + ".";
            String label = req(p, pre + "label");
            String dir = req(p, pre + "dir");
            if (out.stream().anyMatch(w -> w.label().equals(label))) {
                throw new ConfigException("Duplicate watch label: " + label);
            }
            out.add(new WatchSpec(label, Path.of(dir).toAbsolutePath().normalize(), secs(p, pre + "stable.seconds", 10, 1)));
        }
        return out;
    }

    /** A duration given in {@code unitSeconds}-second units (default 1). Fractions are allowed (tests use them). */
    private static Duration secs(Properties p, String key, double def, double unitSeconds) {
        String v = trim(p.getProperty(key));
        double d = v == null ? def : Double.parseDouble(v);
        return Duration.ofMillis((long) (d * unitSeconds * 1000));
    }

    private static String req(Properties p, String key) {
        String v = trim(p.getProperty(key));
        if (v == null) {
            throw new ConfigException(key + " is required");
        }
        return v;
    }

    private static String trim(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static List<Integer> ints(String s) {
        List<Integer> out = new ArrayList<>();
        for (String w : s.split(",")) {
            if (!w.isBlank()) {
                out.add(Integer.parseInt(w.trim()));
            }
        }
        return out;
    }

    private static List<String> words(String s) {
        List<String> out = new ArrayList<>();
        for (String w : s.split(",")) {
            if (!w.isBlank()) {
                out.add(w.trim());
            }
        }
        return out;
    }
}
