package com.oak.dms.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Watches one export folder. A PDF is taken only when it is quiet: not touched for stable-for, the same size and mtime on
 * two consecutive looks, and it opens as a complete PDF. It is then moved into the spool with a fresh submission id (the
 * sidecar is written before the move) and uploaded to the DMS source whose label matches. Every file gets its own id, so
 * identical content in two files is two submissions.
 */
public class FolderWatcher implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(FolderWatcher.class);

    private final GatewayConfig.WatchSpec spec;
    private final Spool spool;
    private final SourceRegistry sources;
    private final Uploader uploader;
    private final Clock clock;
    private final Duration rescan;
    private final Map<Path, long[]> seen = new HashMap<>();
    private final Set<String> warned = new HashSet<>();
    private volatile boolean running;
    private Thread thread;

    public FolderWatcher(GatewayConfig.WatchSpec spec, Spool spool, SourceRegistry sources, Uploader uploader, Clock clock, Duration rescan) {
        this.spec = spec;
        this.spool = spool;
        this.sources = sources;
        this.uploader = uploader;
        this.clock = clock;
        this.rescan = rescan;
    }

    static boolean ignorable(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return !n.endsWith(".pdf") || n.startsWith("~") || n.startsWith(".") || n.endsWith(".tmp");
    }

    /** One pass over the folder. Returns how many files were claimed. */
    public synchronized int scanOnce() {
        int claimed = 0;
        Set<Path> present = new HashSet<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(spec.dir())) {
            for (Path p : ds) {
                if (ignorable(p.getFileName().toString())) {
                    continue;
                }
                BasicFileAttributes a;
                try {
                    a = Files.readAttributes(p, BasicFileAttributes.class);
                } catch (IOException e) {
                    continue;
                }
                if (!a.isRegularFile()) {
                    continue;
                }
                present.add(p);
                long[] now = {a.size(), a.lastModifiedTime().toMillis()};
                long[] prev = seen.put(p, now);
                if (prev == null || prev[0] != now[0] || prev[1] != now[1]) {
                    continue; // first sighting, or still changing
                }
                if (clock.millis() - now[1] < spec.stableFor().toMillis()) {
                    continue;
                }
                if (!PdfFiles.looksComplete(p)) {
                    continue;
                }
                if (sources.usable(spec.label()).isEmpty()) {
                    if (warned.add("src")) {
                        log.warn("Watch \"{}\": no enabled DMS source with this label; files stay in place until one is registered", spec.label());
                    }
                    continue;
                }
                if (!spool.hasRoom()) {
                    if (warned.add("full")) {
                        log.warn("Watch \"{}\": the spool is full; files stay in place", spec.label());
                    }
                    continue;
                }
                warned.clear();
                if (claim(p)) {
                    claimed++;
                    seen.remove(p);
                }
            }
        } catch (IOException e) {
            log.warn("Watch \"{}\": cannot read folder ({})", spec.label(), e.getClass().getSimpleName());
        }
        seen.keySet().retainAll(present);
        return claimed;
    }

    private boolean claim(Path file) {
        Spool.Sidecar meta = new Spool.Sidecar();
        meta.kind = "source";
        meta.sourceLabel = spec.label();
        meta.filename = file.getFileName().toString();
        meta.submissionId = "file-" + UUID.randomUUID();
        Spool.Entry entry;
        try {
            entry = spool.adopt(file, meta);
        } catch (IOException e) {
            log.debug("Watch \"{}\": {} could not be claimed yet ({})", spec.label(), meta.filename, e.getClass().getSimpleName());
            return false;
        }
        try {
            entry.data.sha256 = PdfFiles.sha256(entry.pdf);
            spool.save(entry);
        } catch (IOException e) {
            log.warn("Watch \"{}\": checksum deferred ({})", spec.label(), e.getClass().getSimpleName());
        }
        uploader.attempt(entry);
        return true;
    }

    public void start() {
        running = true;
        thread = new Thread(this::loop, "watch-" + spec.label());
        thread.setDaemon(true);
        thread.start();
    }

    private void loop() {
        WatchService ws = null;
        try {
            ws = spec.dir().getFileSystem().newWatchService();
            spec.dir().register(ws, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY);
        } catch (IOException | RuntimeException e) {
            log.warn("Watch \"{}\": file events unavailable, relying on the periodic rescan", spec.label());
        }
        long last = 0;
        while (running) {
            try {
                boolean event = false;
                if (ws != null) {
                    WatchKey k = ws.poll(1, TimeUnit.SECONDS);
                    if (k != null) {
                        k.pollEvents();
                        k.reset();
                        event = true;
                    }
                } else {
                    Thread.sleep(1000);
                }
                long now = System.currentTimeMillis();
                if (event || now - last >= rescan.toMillis()) {
                    // after an event look again in ~2s, so a finished file does not wait for the full rescan interval
                    last = event ? now - Math.max(0, rescan.toMillis() - 2000) : now;
                    scanOnce();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (RuntimeException e) {
                log.error("Watch \"{}\" pass failed: {}", spec.label(), e.getClass().getSimpleName());
            }
        }
        if (ws != null) {
            try {
                ws.close();
            } catch (IOException ignored) {
                // closing
            }
        }
    }

    @Override
    public void close() {
        running = false;
        if (thread != null) {
            thread.interrupt();
        }
    }
}
