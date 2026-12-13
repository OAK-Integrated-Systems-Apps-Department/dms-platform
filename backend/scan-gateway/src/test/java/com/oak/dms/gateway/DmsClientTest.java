package com.oak.dms.gateway;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DmsClientTest {
    @TempDir
    Path tmp;
    FakeDms dms;
    Path file;

    @BeforeEach
    void setUp() throws Exception {
        dms = new FakeDms();
        dms.addSource("S", true);
        file = tmp.resolve("f.pdf");
        Files.write(file, T.pdf("x"));
    }

    @AfterEach
    void tearDown() {
        dms.close();
    }

    DmsClient client(String key) {
        return new DmsClient(dms.url, key, Duration.ofSeconds(2), Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofMillis(300));
    }

    DmsClient.UploadResult upload(int status, String body) throws Exception {
        dms.forcedDocumentResponse = new FakeDms.Forced(status, body);
        return client(dms.key).uploadSourceDocument(dms.sourceIds.get("S"), "sub-1", PdfFiles.sha256(file), "f.pdf", file);
    }

    @Test
    void mapsEveryDocumentResponseOfTheContract() throws Exception {
        assertThat(upload(201, "{\"state\":\"accepted\",\"documentId\":\"d1\"}").state()).isEqualTo(DmsClient.UploadState.ACCEPTED);
        assertThat(upload(200, "{\"state\":\"accepted\"}").state()).isEqualTo(DmsClient.UploadState.ACCEPTED);
        assertThat(upload(202, "{\"state\":\"received\"}").state()).isEqualTo(DmsClient.UploadState.HANDED_OVER);
        var rejected = upload(422, "{\"state\":\"rejected\",\"message\":\"Virus\"}");
        assertThat(rejected.state()).isEqualTo(DmsClient.UploadState.REJECTED);
        assertThat(rejected.message()).isEqualTo("Virus");
        assertThat(upload(409, "{\"code\":\"SUBMISSION_IN_PROGRESS\"}").state()).isEqualTo(DmsClient.UploadState.RETRY);
        assertThat(upload(409, "{\"code\":\"SUBMISSION_CONFLICT\"}").state()).isEqualTo(DmsClient.UploadState.CONFLICT);
        assertThat(upload(400, "{\"code\":\"CHECKSUM_MISMATCH\"}").state()).isEqualTo(DmsClient.UploadState.BAD_FILE);
        assertThat(upload(400, "{\"code\":\"NOT_A_COMPLETE_PDF\"}").state()).isEqualTo(DmsClient.UploadState.BAD_FILE);
        assertThat(upload(503, "").state()).isEqualTo(DmsClient.UploadState.RETRY);
        assertThat(upload(404, "{\"code\":\"SCAN_NOT_FOUND\"}").state()).isEqualTo(DmsClient.UploadState.SOURCE_UNAVAILABLE);
        assertThat(upload(409, "{\"code\":\"SOURCE_DISABLED\"}").state()).isEqualTo(DmsClient.UploadState.SOURCE_UNAVAILABLE);
    }

    @Test
    void jobUploadLeaseErrorsMeanStopWorking() throws Exception {
        for (String[] c : new String[][] {{"409", "LEASE_EXPIRED"}, {"403", "LEASE_INVALID"}, {"409", "JOB_NOT_ACTIVE"}}) {
            dms.forcedDocumentResponse = new FakeDms.Forced(Integer.parseInt(c[0]), "{\"code\":\"" + c[1] + "\"}");
            var r = client(dms.key).uploadJobDocument("j", "lease", "s", PdfFiles.sha256(file), "f.pdf", file);
            assertThat(r.state()).isEqualTo(DmsClient.UploadState.LEASE_LOST);
        }
    }

    @Test
    void unauthorizedBacksOffButDoesNotThrowOnUpload() throws Exception {
        DmsClient bad = client("wrong");
        var r = bad.uploadSourceDocument(dms.sourceIds.get("S"), "s", PdfFiles.sha256(file), "f.pdf", file);
        assertThat(r.state()).isEqualTo(DmsClient.UploadState.UNAUTHORIZED);
        assertThat(bad.isBlocked()).isTrue();
        assertThatThrownBy(() -> client("wrong").claim()).isInstanceOf(DmsClient.DmsUnavailableException.class);
        Thread.sleep(400);
        assertThat(bad.isBlocked()).isFalse();
    }

    @Test
    void unreachableServerIsRetryable() throws Exception {
        DmsClient c = new DmsClient("http://127.0.0.1:1", "k", Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1));
        assertThat(c.uploadSourceDocument("s", "id", "00", "f.pdf", file).state()).isEqualTo(DmsClient.UploadState.RETRY);
    }
}
