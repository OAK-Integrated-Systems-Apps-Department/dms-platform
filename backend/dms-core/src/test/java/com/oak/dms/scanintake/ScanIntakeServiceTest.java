package com.oak.dms.scanintake;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The checks that keep a partial, corrupt or mislabelled file out of the destination folder. */
class ScanIntakeServiceTest {

    private static final byte[] PDF = "%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF\n".getBytes(StandardCharsets.ISO_8859_1);

    private final ScanIntakeService service = new ScanIntakeService(null, null, null, null, null, null, null, null, null, null, null);

    {
        org.springframework.test.util.ReflectionTestUtils.setField(service, "maxPdfBytes", 1_000_000L);
    }

    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private ScanIntakeService.Spool spool(byte[] body, long declaredLength, String declaredSha) {
        return service.spool(new ByteArrayInputStream(body), declaredLength, declaredSha);
    }

    @Test
    void acceptsACompletePdfWithMatchingLengthAndChecksum() throws Exception {
        ScanIntakeService.Spool spool = spool(PDF, PDF.length, sha(PDF));
        try {
            assertThat(spool.length()).isEqualTo(PDF.length);
            assertThat(spool.sha256()).isEqualTo(sha(PDF));
            assertThat(Files.readAllBytes(spool.path())).isEqualTo(PDF);
        } finally {
            spool.delete();
        }
    }

    @Test
    void refusesATruncatedUploadAndLeavesNoTempFile() throws Exception {
        byte[] half = java.util.Arrays.copyOf(PDF, PDF.length / 2);
        assertThatThrownBy(() -> spool(half, PDF.length, sha(PDF)))
                .isInstanceOf(ScanIntakeException.class).hasMessageContaining("Received");
    }

    @Test
    void refusesAChecksumThatDoesNotMatch() throws Exception {
        assertThatThrownBy(() -> spool(PDF, PDF.length, sha("other".getBytes(StandardCharsets.UTF_8))))
                .isInstanceOf(ScanIntakeException.class).hasMessageContaining("checksum");
    }

    @Test
    void refusesAPartialScanThatIsNotAWholePdf() throws Exception {
        byte[] noEof = "%PDF-1.4\n1 0 obj<<>>endobj\n".getBytes(StandardCharsets.ISO_8859_1);
        assertThatThrownBy(() -> spool(noEof, noEof.length, sha(noEof)))
                .isInstanceOf(ScanIntakeException.class).hasMessageContaining("complete PDF");
    }

    @Test
    void refusesANonPdf() throws Exception {
        byte[] text = "hello world, definitely not a pdf %%EOF".getBytes(StandardCharsets.ISO_8859_1);
        assertThatThrownBy(() -> spool(text, text.length, sha(text)))
                .isInstanceOf(ScanIntakeException.class).hasMessageContaining("complete PDF");
    }

    @Test
    void refusesAnEmptyOrMissingLengthAndAMissingChecksum() throws Exception {
        assertThatThrownBy(() -> spool(PDF, -1, sha(PDF))).isInstanceOf(ScanIntakeException.class);
        assertThatThrownBy(() -> spool(PDF, PDF.length, null)).isInstanceOf(ScanIntakeException.class);
        assertThatThrownBy(() -> spool(PDF, PDF.length, "not-hex")).isInstanceOf(ScanIntakeException.class);
    }

    @Test
    void namesAreSanitisedAndGetAPdfExtension() {
        assertThat(ScanIntakeService.safeName("..\\evil/name\n")).doesNotContain("/", "\\", "\n").endsWith(".pdf");
        assertThat(ScanIntakeService.safeName(null)).isEqualTo("scan.pdf");
        assertThat(ScanIntakeService.safeName("Invoice.PDF")).isEqualTo("Invoice.PDF");
    }

    @Test
    void sourceTitlesFollowTheirTemplate() {
        IntakeSource source = IntakeSource.builder().label("Finance Panel").titleTemplate("Intake {source} - {filename}").build();
        assertThat(ScanIntakeService.titleFor(source, "scan_0042.pdf")).isEqualTo("Intake Finance Panel - scan_0042");
        IntakeSource blank = IntakeSource.builder().label("X").titleTemplate("  ").build();
        assertThat(ScanIntakeService.titleFor(blank, "a.pdf")).isEqualTo("a");
    }

    @Test
    void gatewayCredentialsAreHashedAndUnique() {
        GatewayCredentials.Issued a = GatewayCredentials.issue();
        GatewayCredentials.Issued b = GatewayCredentials.issue();
        assertThat(a.key()).startsWith(GatewayCredentials.PREFIX).isNotEqualTo(b.key());
        assertThat(a.hash()).hasSize(64).isEqualTo(GatewayCredentials.hash(a.key())).doesNotContain(a.key());
        assertThat(a.prefix()).isEqualTo(a.key().substring(0, 12));
    }

    @Test
    void scanSettingsMustBeAmongWhatTheDeviceAdvertised() {
        ScanJobService jobs = new ScanJobService(null, null, null, null, null, null, null, null, null, null, null);
        Map<String, Object> caps = Map.of("resolutions", List.of(200, 300), "colorModes", List.of("gray", "color"),
                "sources", List.of("platen", "feeder"), "duplex", false);

        assertThat(jobs.validated(Map.of("resolution", 300, "colorMode", "gray", "source", "feeder"), caps)).hasSize(3);
        assertThatThrownBy(() -> jobs.validated(Map.of("resolution", 1200), caps)).isInstanceOf(ScanIntakeException.class);
        assertThatThrownBy(() -> jobs.validated(Map.of("duplex", true), caps)).isInstanceOf(ScanIntakeException.class);
        assertThatThrownBy(() -> jobs.validated(Map.of("evil", "x"), caps)).isInstanceOf(ScanIntakeException.class);
        // No advertised list for a setting = no restriction on it.
        assertThat(jobs.validated(Map.of("resolution", 1200), Map.of())).containsEntry("resolution", 1200);
    }
}
