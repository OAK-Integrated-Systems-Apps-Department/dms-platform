package com.oak.dms.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Wires the pieces together and runs the loops: heartbeat, job polling, upload retries, folder watchers. */
public class GatewayService implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(GatewayService.class);

    private final GatewayConfig config;
    private final DmsClient client;
    private final Spool spool;
    private final SourceRegistry sources = new SourceRegistry();
    private final Uploader uploader;
    private final List<ScannerAdapter> adapters;
    private final List<FolderWatcher> watchers = new ArrayList<>();
    private final Set<String> busy = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(3, r -> daemon(r, "gateway-timer"));
    private final ExecutorService jobPool = Executors.newCachedThreadPool(r -> daemon(r, "gateway-job"));
    private final JobRunner jobRunner;

    public GatewayService(GatewayConfig config) {
        this.config = config;
        this.client = new DmsClient(config);
        this.spool = new Spool(config.spoolDir, config.maxSpoolBytes, config.retention);
        this.uploader = new Uploader(client, spool, sources, config.retryBase, config.retryMax, config.unauthorizedBackoff);
        this.adapters = buildAdapters(config, spool);
        this.jobRunner = new JobRunner(client, spool, uploader, scheduler, config.leaseRenewInterval);
        for (GatewayConfig.WatchSpec w : config.watches) {
            watchers.add(new FolderWatcher(w, spool, sources, uploader, Clock.systemUTC(), config.rescanInterval));
        }
    }

    static List<ScannerAdapter> buildAdapters(GatewayConfig c, Spool spool) {
        List<ScannerAdapter> out = new ArrayList<>();
        for (GatewayConfig.EsclScanner s : c.esclScanners) {
            out.add(new EsclAdapter(s.name(), s.baseUrl(), spool.incomingDir(), c.preferPdf, c.scanTimeout, java.time.Duration.ofMillis(500)));
        }
        for (GatewayConfig.UsbSpec u : c.usbAdapters) {
            out.add(new CommandScannerAdapter(u, spool.incomingDir()));
        }
        return out;
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    public void start() throws IOException {
        spool.init();
        log.info("Gateway starting: {} scanner(s), {} watched folder(s), spool at {}", adapters.size(), watchers.size(), config.spoolDir);
        scheduler.scheduleWithFixedDelay(guard("heartbeat", this::heartbeat), 0, config.heartbeatInterval.toMillis(), TimeUnit.MILLISECONDS);
        scheduler.scheduleWithFixedDelay(guard("claim", this::pollJobs), 1000, config.pollInterval.toMillis(), TimeUnit.MILLISECONDS);
        scheduler.scheduleWithFixedDelay(guard("checks", this::pollChecks), 1500, config.pollInterval.toMillis(), TimeUnit.MILLISECONDS);
        scheduler.scheduleWithFixedDelay(guard("upload", uploader::runPending), 2000, 2000, TimeUnit.MILLISECONDS);
        if (SelfUpdater.enabled(config)) {
            SelfUpdater updater = new SelfUpdater(client, busy::isEmpty, AppSupport.homeDir().resolve("updates"));
            scheduler.scheduleWithFixedDelay(guard("update", updater::checkOnce), 2, 6 * 60, TimeUnit.MINUTES);
        }
        watchers.forEach(FolderWatcher::start);
    }

    private static Runnable guard(String what, Runnable r) {
        return () -> {
            try {
                r.run();
            } catch (DmsClient.DmsUnavailableException e) {
                log.warn("{}: DMS unavailable ({})", what, e.getMessage());
            } catch (RuntimeException e) {
                log.error("{} failed: {}", what, e.getClass().getSimpleName());
            }
        };
    }

    List<Map<String, Object>> heartbeatPayload() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (ScannerAdapter a : adapters) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("deviceKey", a.deviceKey());
            m.put("label", a.label());
            m.put("adapterType", a.adapterType());
            m.put("deviceRef", a.deviceRef());
            m.put("capabilities", a.capabilities());
            list.add(m);
        }
        return list;
    }

    /** Package-visible so tests can drive the loops deterministically. */
    void heartbeat() {
        if (client.isBlocked()) {
            return;
        }
        sources.update(client.heartbeat(heartbeatPayload()));
        for (GatewayConfig.WatchSpec w : config.watches) {
            if (sources.find(w.label()).isEmpty()) {
                log.warn("Watch \"{}\" has no matching source in the DMS; register a source with exactly this label", w.label());
            }
        }
    }

    private static final int MAX_PARALLEL_SCANS = 8;
    private final Map<String, ScannerAdapter> onDemand = new ConcurrentHashMap<>();

    /**
     * The adapter for a claimed job: a scanner from the configuration file, or - for a scanner someone added by its
     * IP address in the DMS - an eSCL adapter built from the job. The second kind is accepted only for an office
     * (private IPv4) address, so the DMS can never point this machine at an outside host.
     */
    ScannerAdapter adapterFor(DmsClient.ClaimedJob job) {
        return adapterFor(job.deviceKey(), job.adapterType(), job.deviceRef());
    }

    ScannerAdapter adapterFor(String deviceKey, String adapterType, String deviceRef) {
        ScannerAdapter configured = adapters.stream().filter(a -> a.deviceKey().equals(deviceKey)).findFirst().orElse(null);
        if (configured != null) {
            return configured;
        }
        if (!isOfficeEsclRef(adapterType, deviceRef)) {
            return null;
        }
        return onDemand.computeIfAbsent(deviceKey, k -> new EsclAdapter(java.net.URI.create(deviceRef).getHost(),
                deviceRef, spool.incomingDir(), config.preferPdf, config.scanTimeout, java.time.Duration.ofMillis(500)));
    }

    /** One connection check or test scan asked for from the DMS Scanners page, if any is waiting. */
    void pollChecks() {
        if (client.isBlocked() || busy.size() >= MAX_PARALLEL_SCANS) {
            return;
        }
        client.claimCheck().ifPresent(check -> jobPool.execute(() -> runCheck(check)));
    }

    void runCheck(DmsClient.ClaimedCheck check) {
        try {
            ScannerAdapter adapter = adapterFor(check.deviceKey(), check.adapterType(), check.deviceRef());
            if (adapter == null) {
                client.postCheckResult(check.checkId(), false, "ADAPTER_UNAVAILABLE", "This gateway has no adapter or driver for that kind "
                        + "of scanner. Only network scanners at an office address (eSCL/AirScan) and the USB helpers set up on the "
                        + "gateway PC can be used; other scanners can send files through scan-to-folder.");
                return;
            }
            if ("connection".equals(check.kind())) {
                Probe p = adapter.probe();
                client.postCheckResult(check.checkId(), p.ok(), p.code(), p.message(), p.ok() ? adapter.capabilities() : null);
                return;
            }
            Probe p = adapter.probe(); // a scan is pointless if the device cannot even be reached
            if (!p.ok()) {
                client.postCheckResult(check.checkId(), false, p.code(), p.message());
                return;
            }
            if (!busy.add(adapter.deviceKey())) {
                client.postCheckResult(check.checkId(), false, "DEVICE_BUSY", "The scanner is busy with another scan.");
                return;
            }
            try {
                ScanOutcome o = adapter.scan(safeSettings(adapter.capabilities()), CancelSignal.NEVER, LeaseRenewer.NONE);
                if (o.pdf != null) {
                    try {
                        java.nio.file.Files.deleteIfExists(o.pdf); // a test page is never kept or uploaded
                    } catch (IOException ignored) {
                        // best effort
                    }
                }
                if (o.isSuccess()) {
                    client.postCheckResult(check.checkId(), true, null, "A test page was scanned successfully (it was not saved).", adapter.capabilities());
                } else {
                    client.postCheckResult(check.checkId(), false, o.errorCode == null ? "TEST_SCAN_FAILED" : o.errorCode,
                            o.message == null ? "The test scan did not complete." : o.message);
                }
            } finally {
                busy.remove(adapter.deviceKey());
            }
        } catch (RuntimeException e) {
            log.warn("Check {} could not be completed: {}", check.checkId(), e.getClass().getSimpleName());
            try {
                client.postCheckResult(check.checkId(), false, "TEST_SCAN_FAILED", "The gateway could not run the check.");
            } catch (RuntimeException ignored) {
                // the DMS expires it
            }
        }
    }

    /** Settings the device itself declared, so a test never fails merely because of a made-up resolution or mode. */
    static ScanSettings safeSettings(Map<String, Object> caps) {
        int res = 300;
        if (caps.get("resolutions") instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Number) {
            List<Integer> all = l.stream().map(x -> ((Number) x).intValue()).sorted().toList();
            res = all.contains(200) ? 200 : all.contains(300) ? 300 : all.get(0);
        }
        String color = caps.get("colorModes") instanceof List<?> c && !c.isEmpty() ? String.valueOf(c.get(0)) : "color";
        String source = caps.get("sources") instanceof List<?> s && !s.isEmpty()
                ? (s.contains("platen") ? "platen" : String.valueOf(s.get(0))) : "platen";
        return new ScanSettings(res, color, source, false);
    }

    /** {@code http(s)://<10.x | 172.16-31.x | 192.168.x>[:port]/eSCL} and nothing else. */
    static boolean isOfficeEsclRef(String adapterType, String ref) {
        if (!"escl".equals(adapterType) || ref == null) {
            return false;
        }
        java.net.URI uri;
        try {
            uri = java.net.URI.create(ref);
        } catch (IllegalArgumentException e) {
            return false;
        }
        String host = uri.getHost();
        if (host == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                || !"/eSCL".equalsIgnoreCase(uri.getPath() == null ? "" : uri.getPath().replaceAll("/+$", ""))) {
            return false;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(\\d{1,3})[.](\\d{1,3})[.](\\d{1,3})[.](\\d{1,3})$").matcher(host);
        if (!m.matches()) {
            return false;
        }
        int a = Integer.parseInt(m.group(1));
        int b = Integer.parseInt(m.group(2));
        int c = Integer.parseInt(m.group(3));
        int d = Integer.parseInt(m.group(4));
        if (b > 255 || c > 255 || d > 255) {
            return false;
        }
        return a == 10 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168);
    }

    void pollJobs() {
        if (client.isBlocked() || busy.size() >= MAX_PARALLEL_SCANS || !spool.hasRoom()) {
            return;
        }
        client.claim().ifPresent(job -> {
            ScannerAdapter adapter = adapterFor(job);
            if (adapter == null) {
                log.warn("Job={} is for an unknown device; reporting failure", job.jobId());
                client.postStatus(job.jobId(), job.leaseToken(), "failed", "UNKNOWN_DEVICE", "This gateway has no scanner with that key.");
                return;
            }
            if (!busy.add(adapter.deviceKey())) {
                client.postStatus(job.jobId(), job.leaseToken(), "failed", "DEVICE_BUSY", "The scanner is busy with another scan.");
                return;
            }
            jobPool.execute(() -> {
                try {
                    log.info("Job={} claimed for {}", job.jobId(), adapter.label());
                    jobRunner.run(job, adapter);
                } catch (RuntimeException e) {
                    log.error("Job={} crashed: {}", job.jobId(), e.getClass().getSimpleName());
                } finally {
                    busy.remove(adapter.deviceKey());
                }
            });
        });
    }

    Uploader uploader() {
        return uploader;
    }

    Spool spool() {
        return spool;
    }

    @Override
    public void close() {
        watchers.forEach(FolderWatcher::close);
        scheduler.shutdownNow();
        jobPool.shutdown();
        try {
            if (!jobPool.awaitTermination(10, TimeUnit.SECONDS)) {
                jobPool.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        log.info("Gateway stopped; unsent files stay in the spool and resume on the next start");
    }
}
