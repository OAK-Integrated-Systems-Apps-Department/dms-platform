package com.oak.dms.gateway;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class FolderWatcherTest {
    @TempDir
    Path tmp;
    FakeDms dms;
    Path watch;
    Path spoolDir;

    @BeforeEach
    void setUp() throws Exception {
        dms = new FakeDms();
        dms.addSource("Finance Export", true);
        watch = Files.createDirectory(tmp.resolve("export"));
        spoolDir = tmp.resolve("spool");
    }

    @AfterEach
    void tearDown() {
        dms.close();
    }

    class Rig {
        final Spool spool;
        final SourceRegistry sources = new SourceRegistry();
        final Uploader uploader;
        final FolderWatcher watcher;

        Rig(long maxBytes, Duration stable, Clock clock, Duration uploadTimeout) throws Exception {
            spool = new Spool(spoolDir, maxBytes, Duration.ZERO);
            spool.init();
            sources.update(List.of(new DmsClient.Source(dms.sourceIds.get("Finance Export"), "Finance Export", "watched_folder", true)));
            DmsClient client = new DmsClient(dms.url, dms.key, Duration.ofSeconds(2), Duration.ofSeconds(5), uploadTimeout, Duration.ofMillis(300));
            uploader = new Uploader(client, spool, sources, Duration.ofMillis(10), Duration.ofMillis(50), Duration.ofMillis(100));
            watcher = new FolderWatcher(new GatewayConfig.WatchSpec("Finance Export", watch, stable), spool, sources, uploader, clock,
                    Duration.ofSeconds(15));
        }
    }

    Rig rig() throws Exception {
        return new Rig(Long.MAX_VALUE, Duration.ZERO, Clock.systemUTC(), Duration.ofSeconds(5));
    }

    @Test
    void partialFileIsNotPickedUpUntilCompleteAndStable() throws Exception {
        Rig r = rig();
        byte[] full = T.pdf("invoice");
        Path f = watch.resolve("invoice.pdf");
        Files.write(f, java.util.Arrays.copyOf(full, full.length - 12)); // writer still busy: no %%EOF yet
        assertThat(r.watcher.scanOnce()).isZero();
        assertThat(r.watcher.scanOnce()).isZero();
        Files.write(f, full); // finished
        assertThat(r.watcher.scanOnce()).as("first look at the changed file").isZero();
        assertThat(r.watcher.scanOnce()).isEqualTo(1);
        assertThat(dms.documents).hasSize(1);
        assertThat(dms.documents.get(0).bytes()).isEqualTo(full);
        assertThat(Files.exists(f)).isFalse();
        assertThat(T.files(spoolDir.resolve("processing"), ".pdf")).isZero();
    }

    @Test
    void fileMustAlsoBeQuietForTheConfiguredTime() throws Exception {
        Path f = watch.resolve("a.pdf");
        Files.write(f, T.pdf("a"));
        long mtime = Files.getLastModifiedTime(f).toMillis();
        MutableClock clock = new MutableClock(mtime + 1000);
        Rig r = new Rig(Long.MAX_VALUE, Duration.ofSeconds(5), clock, Duration.ofSeconds(5));
        r.watcher.scanOnce();
        assertThat(r.watcher.scanOnce()).as("only 1s old").isZero();
        clock.now = mtime + 6000;
        assertThat(r.watcher.scanOnce()).isEqualTo(1);
    }

    @Test
    void temporaryNamesAndNonPdfsAreIgnored() throws Exception {
        Rig r = rig();
        for (String n : List.of("~lock.pdf", ".hidden.pdf", "x.pdf.tmp", "notes.txt", "scan.PDF.part")) {
            Files.write(watch.resolve(n), T.pdf(n));
        }
        r.watcher.scanOnce();
        r.watcher.scanOnce();
        assertThat(dms.documents).isEmpty();
        assertThat(Files.list(watch).count()).isEqualTo(5);
    }

    @Test
    void identicalContentInTwoFilesIsTwoSubmissions() throws Exception {
        Rig r = rig();
        Files.write(watch.resolve("one.pdf"), T.pdf("same"));
        Files.write(watch.resolve("two.pdf"), T.pdf("same"));
        r.watcher.scanOnce();
        assertThat(r.watcher.scanOnce()).isEqualTo(2);
        assertThat(dms.documents).hasSize(2);
        assertThat(Set.copyOf(dms.uploadSubmissionIds)).hasSize(2);
    }

    @Test
    void rejectedFileGoesToTheErrorQueueWithAReason() throws Exception {
        Rig r = rig();
        dms.rejectUploads = true;
        Files.write(watch.resolve("bad.pdf"), T.pdf("bad"));
        r.watcher.scanOnce();
        r.watcher.scanOnce();
        assertThat(T.files(spoolDir.resolve("error"), ".pdf")).isEqualTo(1);
        assertThat(T.files(spoolDir.resolve("error"), ".reason")).isEqualTo(1);
        assertThat(T.files(spoolDir.resolve("processing"), ".pdf")).isZero();
        assertThat(Files.list(watch).count()).isZero();
        String reason = Files.readString(Files.list(spoolDir.resolve("error")).filter(p -> p.toString().endsWith(".reason")).findFirst().orElseThrow(),
                StandardCharsets.UTF_8);
        assertThat(reason).contains("REJECTED").contains("Infected file");
        assertThat(dms.documents).isEmpty();
    }

    @Test
    void restartMidUploadResumesWithTheSameSubmissionId() throws Exception {
        dms.delayFirstUploadResponseMs = 1500;
        Rig first = new Rig(Long.MAX_VALUE, Duration.ZERO, Clock.systemUTC(), Duration.ofMillis(400));
        Files.write(watch.resolve("big.pdf"), T.pdf("big"));
        first.watcher.scanOnce();
        first.watcher.scanOnce(); // upload times out: server has it, the gateway never heard
        assertThat(dms.documents).hasSize(1);
        assertThat(T.files(spoolDir.resolve("processing"), ".pdf")).isEqualTo(1);
        String firstId = first.spool.pending().get(0).data.submissionId;

        // "restart": brand-new objects over the same spool directory
        Rig second = rig();
        assertThat(second.spool.pending()).hasSize(1);
        assertThat(second.spool.pending().get(0).data.submissionId).isEqualTo(firstId);
        assertThat(second.uploader.runPending()).isEqualTo(1);
        assertThat(dms.documents).hasSize(1);
        assertThat(Set.copyOf(dms.uploadSubmissionIds)).containsExactly(firstId);
        assertThat(T.files(spoolDir.resolve("processing"), ".pdf")).isZero();
    }

    @Test
    void disabledOrUnknownSourceLeavesTheFileInPlace() throws Exception {
        Rig r = rig();
        r.sources.update(List.of(new DmsClient.Source(dms.sourceIds.get("Finance Export"), "Finance Export", "watched_folder", false)));
        Files.write(watch.resolve("a.pdf"), T.pdf("a"));
        r.watcher.scanOnce();
        assertThat(r.watcher.scanOnce()).isZero();
        assertThat(Files.exists(watch.resolve("a.pdf"))).isTrue();
        r.sources.update(List.of());
        assertThat(r.watcher.scanOnce()).isZero();
        assertThat(dms.uploadSubmissionIds).isEmpty();
    }

    @Test
    void sourceDisabledAfterClaimKeepsTheFileInTheSpool() throws Exception {
        Rig r = rig();
        dms.sourceEnabled.put("Finance Export", false); // DMS switched it off; gateway has not heard yet
        Files.write(watch.resolve("a.pdf"), T.pdf("a"));
        r.watcher.scanOnce();
        r.watcher.scanOnce();
        assertThat(dms.documents).isEmpty();
        assertThat(T.files(spoolDir.resolve("processing"), ".pdf")).isEqualTo(1);
        assertThat(T.files(spoolDir.resolve("error"), ".pdf")).isZero();
    }

    @Test
    void fullSpoolLeavesFilesInPlace() throws Exception {
        Rig r = new Rig(10, Duration.ZERO, Clock.systemUTC(), Duration.ofSeconds(5));
        Files.write(spoolDir.resolve("processing/other.pdf"), new byte[100]);
        assertThat(r.spool.hasRoom()).isFalse();
        Files.write(watch.resolve("a.pdf"), T.pdf("a"));
        r.watcher.scanOnce();
        assertThat(r.watcher.scanOnce()).isZero();
        assertThat(Files.exists(watch.resolve("a.pdf"))).isTrue();
    }

    @Test
    void orphanSidecarsAreDroppedAndScratchIsWipedOnInit() throws Exception {
        Rig r = rig();
        Files.writeString(spoolDir.resolve("processing/orphan.json"), "{}");
        Files.write(spoolDir.resolve("incoming/leftover.pdf"), T.pdf("x"));
        r.spool.init();
        assertThat(r.spool.pending()).isEmpty();
        assertThat(T.files(spoolDir.resolve("incoming"), ".pdf")).isZero();
    }

    static class MutableClock extends Clock {
        volatile long now;

        MutableClock(long now) {
            this.now = now;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(now);
        }
    }
}
