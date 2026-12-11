package com.oak.dms.gateway;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CommandScannerAdapterTest {
    @TempDir
    Path tmp;

    static String javaCmd(String behavior) {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        return "\"" + java + "\" -cp \"" + System.getProperty("java.class.path") + "\" com.oak.dms.gateway.FakeScanCommand {output} " + behavior
                + " --res={resolution} --mode={colorMode} --dev={device}";
    }

    CommandScannerAdapter adapter(String behavior, String kind, Duration timeout) {
        var spec = new GatewayConfig.UsbSpec("desk", "sane", "Desk scanner", "epson2:libusb:001:004", javaCmd(behavior), timeout,
                List.of(200, 300), List.of("gray", "color"), List.of("platen"), false, kind);
        return new CommandScannerAdapter(spec, tmp.resolve("incoming"));
    }

    static final ScanSettings OK = new ScanSettings(300, "color", "platen", false);

    @Test
    void successProducesACompletePdf() throws Exception {
        ScanOutcome o = adapter("ok", "pdf", Duration.ofSeconds(30)).scan(OK, CancelSignal.NEVER, LeaseRenewer.NONE);
        assertThat(o.isSuccess()).as(o.errorCode).isTrue();
        assertThat(PdfFiles.looksComplete(o.pdf)).isTrue();
    }

    @Test
    void jpegDirectoryOutputIsAssembledIntoOnePdf() throws Exception {
        ScanOutcome o = adapter("jpegs", "jpeg-dir", Duration.ofSeconds(30)).scan(OK, CancelSignal.NEVER, LeaseRenewer.NONE);
        assertThat(o.isSuccess()).as(o.errorCode).isTrue();
        assertThat(Files.readString(o.pdf, java.nio.charset.StandardCharsets.ISO_8859_1)).contains("/Count 2");
        try (var s = Files.list(tmp.resolve("incoming"))) {
            assertThat(s.toList()).containsExactly(o.pdf); // the page directory is gone
        }
    }

    @Test
    void valuesOutsideTheDeclaredCapabilitiesAreRejectedBeforeAnythingRuns() {
        CommandScannerAdapter a = adapter("ok", "pdf", Duration.ofSeconds(30));
        for (ScanSettings bad : List.of(new ScanSettings(9999, "color", "platen", false),
                new ScanSettings(300, "color; rm -rf /", "platen", false), new ScanSettings(300, "--output-file=x", "platen", false),
                new ScanSettings(300, "color", "feeder", false), new ScanSettings(300, "color", "platen", true))) {
            ScanOutcome o = a.scan(bad, CancelSignal.NEVER, LeaseRenewer.NONE);
            assertThat(o.status).isEqualTo(ScanOutcome.Status.FAILED);
            assertThat(o.errorCode).isEqualTo("UNSUPPORTED_SETTING");
        }
        assertThat(Files.exists(tmp.resolve("incoming"))).isFalse(); // never even started
    }

    @Test
    void argvIsOneItemPerTemplateTokenWithNoShellInvolved() {
        CommandScannerAdapter a = adapter("ok", "pdf", Duration.ofSeconds(30));
        List<String> argv = a.buildArgv(a.validate(OK), tmp.resolve("out.pdf"));
        assertThat(argv).contains("--res=300", "--mode=color", "--dev=epson2:libusb:001:004", tmp.resolve("out.pdf").toString());
    }

    @Test
    void templateMustUseOnlyWhitelistedPlaceholdersAndAnOutput() {
        var base = new GatewayConfig.UsbSpec("x", "wia", "X", "dev", "scan {output} {shell}", Duration.ofSeconds(5), List.of(300),
                List.of("color"), List.of("platen"), false, "pdf");
        assertThatThrownBy(() -> new CommandScannerAdapter(base, tmp)).isInstanceOf(ConfigException.class).hasMessageContaining("{shell}");
        var noOut = new GatewayConfig.UsbSpec("x", "wia", "X", "dev", "scan {device}", Duration.ofSeconds(5), List.of(300),
                List.of("color"), List.of("platen"), false, "pdf");
        assertThatThrownBy(() -> new CommandScannerAdapter(noOut, tmp)).isInstanceOf(ConfigException.class).hasMessageContaining("{output}");
        var optionDevice = new GatewayConfig.UsbSpec("x", "wia", "X", "--evil", "scan {device} {output}", Duration.ofSeconds(5), List.of(300),
                List.of("color"), List.of("platen"), false, "pdf");
        assertThatThrownBy(() -> new CommandScannerAdapter(optionDevice, tmp)).isInstanceOf(ConfigException.class);
    }

    @Test
    void exitCodesMapToFriendlyErrorsAndPartialOutputIsRefused() {
        ScanOutcome jam = adapter("jam", "pdf", Duration.ofSeconds(30)).scan(OK, CancelSignal.NEVER, LeaseRenewer.NONE);
        assertThat(jam.errorCode).isEqualTo("PAPER_JAM");
        ScanOutcome partial = adapter("partial", "pdf", Duration.ofSeconds(30)).scan(OK, CancelSignal.NEVER, LeaseRenewer.NONE);
        assertThat(partial.status).isEqualTo(ScanOutcome.Status.FAILED);
        assertThat(partial.pdf).isNull();
    }

    @Test
    void cancelAndTimeoutKillTheProcess() {
        AtomicBoolean cancel = new AtomicBoolean();
        new Thread(() -> {
            try {
                Thread.sleep(1500);
            } catch (InterruptedException ignored) {
                // test thread
            }
            cancel.set(true);
        }).start();
        ScanOutcome c = adapter("sleep", "pdf", Duration.ofSeconds(30)).scan(OK, cancel::get, LeaseRenewer.NONE);
        assertThat(c.status).isEqualTo(ScanOutcome.Status.CANCELLED);
        ScanOutcome t = adapter("sleep", "pdf", Duration.ofMillis(1500)).scan(OK, CancelSignal.NEVER, LeaseRenewer.NONE);
        assertThat(t.errorCode).isEqualTo("SCAN_TIMEOUT");
    }
}
