package com.oak.dms.gateway;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * The gateway's persistent working area. Layout:
 * <pre>
 *   incoming/       scratch for scans still being acquired (wiped at start-up)
 *   processing/     one NAME.pdf + NAME.json sidecar per file that is owed to the DMS
 *   done-pending/   delivered files kept for the retention period (only if retention &gt; 0)
 *   error/          files the DMS refused or that are unusable, each with a NAME.reason file
 * </pre>
 * The sidecar carries the submission id, so a restart resumes every upload with the SAME id.
 */
public class Spool {
    private static final Logger log = LoggerFactory.getLogger(Spool.class);
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    /** Persisted state of one file. Never contains the gateway key; the lease token is only kept for job uploads. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Sidecar {
        public String id;
        public String kind; // "job" or "source"
        public String jobId;
        public String leaseToken;
        public String sourceLabel;
        public String submissionId;
        public String sha256;
        public String filename;
        public int attempts;
        public String state = "pending";
        public String lastError;
        public String createdAt = Instant.now().toString();
    }

    public static final class Entry {
        public final Path pdf;
        public final Path meta;
        public final Sidecar data;

        Entry(Path pdf, Path meta, Sidecar data) {
            this.pdf = pdf;
            this.meta = meta;
            this.data = data;
        }
    }

    private final Path root;
    private final long maxBytes;
    private final Duration retention;
    private final Path incoming;
    private final Path processing;
    private final Path donePending;
    private final Path error;

    public Spool(Path root, long maxBytes, Duration retention) {
        this.root = root;
        this.maxBytes = maxBytes;
        this.retention = retention;
        this.incoming = root.resolve("incoming");
        this.processing = root.resolve("processing");
        this.donePending = root.resolve("done-pending");
        this.error = root.resolve("error");
    }

    public Path root() {
        return root;
    }

    public Path incomingDir() {
        return incoming;
    }

    public Path errorDir() {
        return error;
    }

    public Path processingDir() {
        return processing;
    }

    public Path donePendingDir() {
        return donePending;
    }

    /** Creates the directories (owner-only on POSIX), wipes scratch from a crashed run, drops orphan sidecars. */
    public void init() throws IOException {
        for (Path d : List.of(root, incoming, processing, donePending, error)) {
            if (!Files.isDirectory(d)) {
                Files.createDirectories(d);
                restrict(d);
            }
        }
        try (Stream<Path> s = Files.list(incoming)) {
            for (Path p : s.toList()) {
                deleteTree(p);
            }
        }
        for (Entry e : pending()) {
            log.debug("Spool recovered an entry for {} {}", e.data.kind, e.data.id);
        }
    }

    private static void restrict(Path dir) {
        try {
            Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"));
        } catch (UnsupportedOperationException | IOException e) {
            // Windows: the directory inherits its parent's ACL. The README says to lock the spool folder down.
        }
    }

    public long usedBytes() {
        long total = 0;
        for (Path d : List.of(incoming, processing, donePending)) {
            try (Stream<Path> s = Files.walk(d)) {
                total += s.filter(Files::isRegularFile).mapToLong(p -> p.toFile().length()).sum();
            } catch (IOException e) {
                // directory vanished: counts as empty
            }
        }
        return total;
    }

    /** False when a new scan or file must not be started. */
    public boolean hasRoom() {
        return usedBytes() < maxBytes;
    }

    // ---- adopting files ----------------------------------------------------------------------------------------------

    /**
     * Takes ownership of {@code source}: writes the sidecar (with its fresh submission id) FIRST, then moves the file into
     * processing/ - atomically if the volumes match, otherwise copy + fsync + delete.
     */
    public Entry adopt(Path source, Sidecar meta) throws IOException {
        String id = UUID.randomUUID().toString();
        meta.id = id;
        if (meta.submissionId == null) {
            meta.submissionId = ("job".equals(meta.kind) ? "job-" + meta.jobId : "file-" + id);
        }
        Path pdf = processing.resolve(id + ".pdf");
        Path metaFile = processing.resolve(id + ".json");
        write(metaFile, meta);
        try {
            moveInto(source, pdf);
        } catch (IOException e) {
            Files.deleteIfExists(metaFile);
            throw e;
        }
        return new Entry(pdf, metaFile, meta);
    }

    static void moveInto(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Path tmp = target.resolveSibling(target.getFileName() + ".copy");
            Files.copy(source, tmp, StandardCopyOption.REPLACE_EXISTING);
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                ch.force(true);
            }
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
            Files.delete(source);
        }
    }

    public void save(Entry e) throws IOException {
        write(e.meta, e.data);
    }

    private static void write(Path file, Sidecar meta) throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.write(tmp, JSON.writeValueAsBytes(meta));
        Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    /** Everything in processing/ that is owed to the DMS. Sidecars without a file are dropped. */
    public List<Entry> pending() throws IOException {
        List<Entry> out = new ArrayList<>();
        try (Stream<Path> s = Files.list(processing)) {
            for (Path m : s.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList()) {
                String base = m.getFileName().toString().replaceFirst("\\.json$", "");
                Path pdf = processing.resolve(base + ".pdf");
                if (!Files.exists(pdf)) {
                    Files.deleteIfExists(m);
                    continue;
                }
                try {
                    out.add(new Entry(pdf, m, JSON.readValue(Files.readAllBytes(m), Sidecar.class)));
                } catch (IOException e) {
                    log.error("Unreadable sidecar {}; moving file to error queue", m.getFileName());
                    Sidecar broken = new Sidecar();
                    broken.id = base;
                    fail(new Entry(pdf, m, broken), "SIDECAR_UNREADABLE", "The spool record for this file is damaged.");
                }
            }
        }
        return out;
    }

    // ---- outcomes -----------------------------------------------------------------------------------------------------

    /** The DMS has the file (201/200/202). Remove it, or keep it for the retention period. */
    public void complete(Entry e) throws IOException {
        if (retention.isZero()) {
            Files.deleteIfExists(e.pdf);
            Files.deleteIfExists(e.meta);
        } else {
            Files.move(e.pdf, donePending.resolve(e.pdf.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            Files.move(e.meta, donePending.resolve(e.meta.getFileName()), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** The file will never be accepted: keep it, with the reason, where an administrator will look. */
    public void fail(Entry e, String code, String message) throws IOException {
        String base = e.pdf.getFileName().toString().replaceFirst("\\.pdf$", "");
        Files.move(e.pdf, error.resolve(base + ".pdf"), StandardCopyOption.REPLACE_EXISTING);
        if (Files.exists(e.meta)) {
            Files.move(e.meta, error.resolve(base + ".json"), StandardCopyOption.REPLACE_EXISTING);
        }
        String reason = "code: " + code + "\nmessage: " + (message == null ? "" : message) + "\nsubmissionId: " + e.data.submissionId
                + "\noriginalName: " + e.data.filename + "\nat: " + Instant.now() + "\n";
        Files.write(error.resolve(base + ".reason"), reason.getBytes(StandardCharsets.UTF_8));
    }

    /** Throws the file away (a scan whose lease was lost must not be uploaded). */
    public void discard(Entry e) throws IOException {
        Files.deleteIfExists(e.pdf);
        Files.deleteIfExists(e.meta);
    }

    /** Deletes delivered files older than the retention period. */
    public void purge() {
        if (retention.isZero()) {
            return;
        }
        Instant cutoff = Instant.now().minus(retention);
        try (Stream<Path> s = Files.list(donePending)) {
            for (Path p : s.toList()) {
                if (Files.getLastModifiedTime(p).toInstant().isBefore(cutoff)) {
                    Files.deleteIfExists(p);
                }
            }
        } catch (IOException e) {
            log.warn("Spool purge failed: {}", e.getClass().getSimpleName());
        }
    }

    private static void deleteTree(Path p) throws IOException {
        if (Files.isDirectory(p)) {
            try (Stream<Path> s = Files.walk(p)) {
                for (Path x : s.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(x);
                }
            }
        } else {
            Files.deleteIfExists(p);
        }
    }
}
