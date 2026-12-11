package com.oak.dms.gateway;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EsclAdapterTest {
    @TempDir
    Path tmp;

    @Test
    void parsesCapabilitiesFromXml() throws Exception {
        EsclAdapter.Caps c = EsclAdapter.parseCapabilities(FakeEscl.capsXml(true));
        assertThat(c.resolutions()).containsExactly(200, 300);
        assertThat(c.colorModes()).containsExactlyInAnyOrder("gray", "color");
        assertThat(c.sources()).containsExactly("platen", "feeder");
        assertThat(c.duplex()).isTrue();
        assertThat(c.pdf()).isTrue();
        assertThat(c.jpeg()).isTrue();
        assertThat(c.maxWidth()).isEqualTo(2550);
    }

    @Test
    void unreachableScannerIsAFriendlyFailure() {
        EsclAdapter a = new EsclAdapter("Gone", "http://127.0.0.1:1/eSCL", tmp, true, Duration.ofSeconds(5), Duration.ofMillis(50));
        ScanOutcome o = a.scan(new ScanSettings(300, "color", "platen", false), CancelSignal.NEVER, LeaseRenewer.NONE);
        assertThat(o.errorCode).isEqualTo("DEVICE_UNREACHABLE");
        assertThat(a.capabilities()).isEmpty();
    }

    @Test
    void jpegWriterProducesAWellFormedPdf() throws Exception {
        Path j = tmp.resolve("a.jpg");
        java.nio.file.Files.write(j, FakeEscl.jpeg());
        Path out = tmp.resolve("o.pdf");
        JpegPdfWriter.write(List.of(j, j, j), 200, out);
        String s = java.nio.file.Files.readString(out, java.nio.charset.StandardCharsets.ISO_8859_1);
        assertThat(s).contains("/Count 3").contains("/MediaBox [0 0 8.64 11.52]");
        // xref offsets point at "N 0 obj"
        int xref = Integer.parseInt(s.substring(s.lastIndexOf("startxref") + 10, s.lastIndexOf("%%EOF")).trim());
        assertThat(s.substring(xref)).startsWith("xref");
        assertThat(PdfFiles.looksComplete(out)).isTrue();
    }
}
