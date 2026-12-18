package com.oak.dms.gateway;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayJobFlowTest {
    @TempDir
    Path tmp;
    FakeDms dms;
    FakeEscl escl;
    GatewayService svc;
    String deviceKey;

    @BeforeEach
    void setUp() throws Exception {
        dms = new FakeDms();
        escl = new FakeEscl();
    }

    @AfterEach
    void tearDown() {
        if (svc != null) {
            svc.close();
        }
        dms.close();
        escl.close();
    }

    GatewayService service(Properties extra) throws Exception {
        Properties p = T.props(tmp.resolve("spool"), dms.url);
        p.setProperty("escl.scanners", "Front desk|" + escl.url);
        p.putAll(extra);
        svc = new GatewayService(T.config(p));
        svc.spool().init();
        deviceKey = "escl:127.0.0.1:" + escl.server.getAddress().getPort();
        return svc;
    }

    FakeDms.Job job(Map<String, Object> settings) {
        return dms.enqueue(deviceKey, settings);
    }

    static final Map<String, Object> SETTINGS = Map.of("resolution", 300, "colorMode", "color", "source", "platen", "duplex", false);

    @Test
    void heartbeatPayloadDescribesScannersAndLearnsSources() throws Exception {
        dms.addSource("Finance", true);
        service(new Properties());
        svc.heartbeat();
        var scanner = dms.heartbeats.get(0).path("scanners").get(0);
        assertThat(scanner.path("deviceKey").asText()).isEqualTo("escl:127.0.0.1:" + escl.server.getAddress().getPort());
        assertThat(scanner.path("label").asText()).isEqualTo("Front desk");
        assertThat(scanner.path("adapterType").asText()).isEqualTo("escl");
        assertThat(scanner.path("deviceRef").asText()).isEqualTo(escl.url);
        var caps = scanner.path("capabilities");
        assertThat(caps.path("resolutions").toString()).isEqualTo("[200,300]");
        assertThat(caps.path("colorModes").toString()).isEqualTo("[\"gray\",\"color\"]");
        assertThat(caps.path("sources").toString()).isEqualTo("[\"platen\",\"feeder\"]");
        assertThat(caps.path("duplex").asBoolean()).isTrue();
    }

    @Test
    void happyPathScansUploadsOnceAndCleansTheSpool() throws Exception {
        service(new Properties());
        FakeDms.Job j = job(SETTINGS);
        svc.pollJobs();
        T.await("document", () -> dms.documents.size() == 1);
        T.await("job completed", () -> "completed".equals(j.status));
        String text = new String(dms.documents.get(0).bytes(), StandardCharsets.ISO_8859_1);
        assertThat(text).startsWith("%PDF-").contains("/Count 2").contains("/DCTDecode").contains("%%EOF");
        assertThat(dms.documents.get(0).submissionId()).isEqualTo("job-" + j.id);
        T.await("spool empty", () -> T.files(tmp.resolve("spool/processing"), ".pdf") == 0);
        assertThat(T.files(tmp.resolve("spool/error"), ".pdf")).isZero();
        assertThat(escl.deleted).isTrue();
    }

    static final Map<String, Object> MULTI = Map.of("resolution", 300, "colorMode", "color", "source", "platen", "duplex", false,
            "multiPage", true);

    @Test
    void heartbeatOffersMultiPageWhenTheScannerCanReturnImages() throws Exception {
        service(new Properties());
        svc.heartbeat();
        assertThat(dms.heartbeats.get(0).path("scanners").get(0).path("capabilities").path("multiPage").asBoolean()).isTrue();
    }

    @Test
    void multiPageJobWaitsForEachPageThenFilesOneDocument() throws Exception {
        escl.pageCount = 1; // a flatbed: one sheet per pass
        service(new Properties());
        FakeDms.Job j = job(MULTI);
        svc.pollJobs();
        T.await("first page held", () -> "awaiting".equals(j.status) && j.pages == 1);
        assertThat(dms.documents).isEmpty(); // nothing is filed while pages are still coming
        j.command = "next";
        T.await("second page held", () -> "awaiting".equals(j.status) && j.pages == 2);
        j.command = "next";
        T.await("third page held", () -> "awaiting".equals(j.status) && j.pages == 3);
        j.command = "finish";
        T.await("document", () -> dms.documents.size() == 1);
        T.await("job completed", () -> "completed".equals(j.status));
        String text = new String(dms.documents.get(0).bytes(), StandardCharsets.ISO_8859_1);
        assertThat(text).startsWith("%PDF-").contains("/Count 3").contains("%%EOF");
        T.await("spool empty", () -> T.files(tmp.resolve("spool/processing"), ".pdf") == 0);
    }

    @Test
    void cancellingAWaitingMultiPageJobKeepsNothing() throws Exception {
        escl.pageCount = 1;
        service(new Properties());
        FakeDms.Job j = job(MULTI);
        svc.pollJobs();
        T.await("first page held", () -> "awaiting".equals(j.status) && j.pages == 1);
        j.cancelRequested = true;
        T.await("job cancelled", () -> "cancelled".equals(j.status));
        assertThat(dms.documents).isEmpty();
        assertThat(T.files(tmp.resolve("spool/processing"), ".pdf")).isZero();
    }

    @Test
    void pageFormatIsDetectedByContentNotByWhatWasRequested() throws Exception {
        escl.pdfSupported = true; // adapter asks for PDF, the fake still serves JPEG pages
        escl.pageCount = 1;
        service(new Properties());
        job(SETTINGS);
        svc.pollJobs();
        // the device claims PDF but returns JPEG bytes: they are detected by content and assembled
        T.await("document", () -> dms.documents.size() == 1);
        assertThat(new String(dms.documents.get(0).bytes(), StandardCharsets.ISO_8859_1)).contains("/Count 1");
    }

    @Test
    void responseLostThenRetryWithSameSubmissionIdYieldsOneDocument() throws Exception {
        Properties p = new Properties();
        p.setProperty("upload.timeout.seconds", "0.5");
        service(p);
        dms.delayFirstUploadResponseMs = 1500; // server accepts, answer arrives after the client gave up
        job(SETTINGS);
        svc.pollJobs();
        T.await("server accepted", () -> dms.documents.size() == 1);
        T.await("retry", () -> {
            svc.uploader().runPending();
            return T.files(tmp.resolve("spool/processing"), ".pdf") == 0;
        });
        assertThat(dms.documents).hasSize(1);
        assertThat(dms.uploadSubmissionIds.size()).isGreaterThanOrEqualTo(2);
        assertThat(Set.copyOf(dms.uploadSubmissionIds)).hasSize(1);
    }

    @Test
    void cancelDuringScanStopsTheScannerAndReportsCancelled() throws Exception {
        escl.mode = FakeEscl.Mode.SLOW;
        service(new Properties());
        FakeDms.Job j = job(SETTINGS);
        svc.pollJobs();
        T.await("scanning", () -> "scanning".equals(j.status));
        j.cancelRequested = true;
        T.await("cancelled", () -> "cancelled".equals(j.status));
        assertThat(dms.documents).isEmpty();
        T.await("device job deleted", () -> escl.deleted);
        assertThat(T.files(tmp.resolve("spool/processing"), ".pdf")).isZero();
    }

    @Test
    void paperJamIsReportedAndNothingIsUploaded() throws Exception {
        escl.mode = FakeEscl.Mode.JAM_AFTER_FIRST;
        service(new Properties());
        FakeDms.Job j = job(SETTINGS);
        svc.pollJobs();
        T.await("failed", () -> "failed".equals(j.status));
        assertThat(j.errorCode).isEqualTo("PAPER_JAM");
        assertThat(dms.documents).isEmpty();
        assertThat(dms.uploadSubmissionIds).isEmpty();
        assertThat(T.files(tmp.resolve("spool/processing"), ".pdf")).isZero();
        T.await("scratch cleaned", () -> T.files(tmp.resolve("spool/incoming"), ".part") + T.files(tmp.resolve("spool/incoming"), ".pdf") == 0);
    }

    @Test
    void emptyFeederIsReportedWithAFriendlyCode() throws Exception {
        escl.mode = FakeEscl.Mode.EMPTY_FEEDER;
        service(new Properties());
        FakeDms.Job j = job(SETTINGS);
        svc.pollJobs();
        T.await("failed", () -> "failed".equals(j.status));
        assertThat(j.errorCode).isEqualTo("FEEDER_EMPTY");
        assertThat(dms.documents).isEmpty();
    }

    @Test
    void leaseExpiryDuringScanStopsWorkAndUploadsNothing() throws Exception {
        escl.mode = FakeEscl.Mode.SLOW;
        service(new Properties());
        FakeDms.Job j = job(SETTINGS);
        svc.pollJobs();
        T.await("scanning", () -> "scanning".equals(j.status));
        j.expireLease = true;
        T.await("device job deleted", () -> escl.deleted);
        assertThat(dms.documents).isEmpty();
        assertThat(j.status).isEqualTo("scanning"); // no further status posts once the lease is gone
        assertThat(dms.uploadSubmissionIds).isEmpty();
    }

    @Test
    void leaseLostAtUploadDiscardsTheScan() throws Exception {
        service(new Properties());
        dms.rejectLeaseOnDocument = true;
        job(SETTINGS);
        svc.pollJobs();
        T.await("upload tried", () -> !dms.uploadSubmissionIds.isEmpty());
        T.await("discarded", () -> T.files(tmp.resolve("spool/processing"), ".pdf") == 0);
        assertThat(dms.documents).isEmpty();
        assertThat(T.files(tmp.resolve("spool/error"), ".pdf")).isZero();
    }

    @Test
    void fullSpoolRefusesToClaimNewJobs() throws Exception {
        Properties p = new Properties();
        p.setProperty("max.spool.bytes", "50");
        service(p);
        java.nio.file.Files.write(tmp.resolve("spool/processing/x.pdf"), new byte[200]);
        job(SETTINGS);
        svc.pollJobs();
        assertThat(dms.claimCalls).isZero();
        assertThat(svc.spool().hasRoom()).isFalse();
    }

    @Test
    void unsupportedSettingFailsTheJob() throws Exception {
        service(new Properties());
        FakeDms.Job j = job(Map.of("resolution", 1234, "colorMode", "color", "source", "platen", "duplex", false));
        svc.pollJobs();
        T.await("failed", () -> "failed".equals(j.status));
        assertThat(j.errorCode).isEqualTo("UNSUPPORTED_SETTING");
        assertThat(escl.served.get()).isZero();
    }
}
