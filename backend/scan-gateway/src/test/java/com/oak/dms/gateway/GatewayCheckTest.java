package com.oak.dms.gateway;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/** Connection checks and test scans: what the gateway reports for each way a scanner can be (un)reachable. */
class GatewayCheckTest {

    @TempDir
    Path tmp;
    FakeDms dms;
    FakeEscl escl;
    GatewayService svc;

    @BeforeEach
    void up() throws Exception {
        dms = new FakeDms();
        escl = new FakeEscl();
        Properties p = T.props(tmp.resolve("spool"), dms.url); // no scanner listed: the DMS page supplies it
        svc = new GatewayService(T.config(p));
        svc.spool().init();
    }

    @AfterEach
    void down() {
        svc.close();
        dms.close();
        escl.close();
    }

    private com.fasterxml.jackson.databind.JsonNode run(String kind, String ref) throws Exception {
        String id = dms.askCheck(kind, "escl:test", ref, "escl");
        svc.pollChecks();
        T.await("check " + id + " answered", () -> dms.checkResults.containsKey(id));
        return dms.checkResults.get(id);
    }

    @Test
    void anAddressOutsideTheOfficeNetworkIsNeverProbed() throws Exception {
        var r = run("connection", escl.url); // loopback is not an office address: the on-demand adapter refuses it
        assertThat(r.path("state").asText()).isEqualTo("failed");
        assertThat(r.path("errorCode").asText()).isEqualTo("ADAPTER_UNAVAILABLE");
        assertThat(escl.served.get()).isZero();
    }

    @Test
    void probeTellsApartUnreachableIncompatibleAndVerified() throws Exception {
        EsclAdapter ok = new EsclAdapter("ok", escl.url, tmp, true, java.time.Duration.ofSeconds(5), java.time.Duration.ofMillis(50));
        assertThat(ok.probe().ok()).isTrue();
        assertThat(ok.probe().message()).contains("eSCL");

        EsclAdapter gone = new EsclAdapter("gone", "http://127.0.0.1:1/eSCL", tmp, true, java.time.Duration.ofSeconds(5), java.time.Duration.ofMillis(50));
        assertThat(gone.probe().code()).isEqualTo("SCANNER_UNREACHABLE");

        EsclAdapter notScanner = new EsclAdapter("printer", escl.url.replace("/eSCL", "/nothing-here"), tmp, true,
                java.time.Duration.ofSeconds(5), java.time.Duration.ofMillis(50));
        Probe p = notScanner.probe();
        assertThat(p.ok()).isFalse();
        assertThat(p.code()).isEqualTo("PROTOCOL_INCOMPATIBLE");
        assertThat(p.message()).contains("scan-to-folder");
    }

    @Test
    void aTestScanScansOnePageAndKeepsNothing() throws Exception {
        Properties p = T.props(tmp.resolve("spool2"), dms.url);
        p.setProperty("escl.scanners", "Front desk|" + escl.url);
        try (GatewayService configured = new GatewayService(T.config(p))) {
            configured.spool().init();
            String key = "escl:127.0.0.1:" + escl.server.getAddress().getPort();
            String id = dms.askCheck("test_scan", key, escl.url, "escl");
            configured.pollChecks();
            T.await("test scan answered", () -> dms.checkResults.containsKey(id));
            var r = dms.checkResults.get(id);
            assertThat(r.path("state").asText()).isEqualTo("passed");
            assertThat(r.path("message").asText()).contains("not saved");
            assertThat(escl.served.get()).as("a page was really scanned").isPositive();
            assertThat(dms.documents).as("nothing was uploaded").isEmpty();
            assertThat(T.files(tmp.resolve("spool2"), ".pdf")).as("nothing was kept").isZero();
        }
    }

    @Test
    void aDeviceTheGatewayCannotDriveSaysSo() throws Exception {
        var r = run("connection", "http://8.8.8.8/eSCL");
        assertThat(r.path("errorCode").asText()).isEqualTo("ADAPTER_UNAVAILABLE");
        assertThat(r.path("message").asText()).contains("scan-to-folder");
    }

    @Test
    void usbHelperThatIsNotInstalledIsReportedAsAMissingDriver() throws Exception {
        Properties p = T.props(tmp.resolve("spool3"), dms.url);
        p.setProperty("usb.adapters", "u1");
        p.setProperty("usb.u1.label", "Old USB scanner");
        p.setProperty("usb.u1.command", "definitely-not-installed-scanhelper --device {device} --out {output}");
        p.setProperty("usb.u1.device", "dev0");
        p.setProperty("usb.u1.output.kind", "pdf");
        p.setProperty("usb.u1.type", "sane");
        try (GatewayService usb = new GatewayService(T.config(p))) {
            usb.spool().init();
            ScannerAdapter a = GatewayService.buildAdapters(T.config(p), usb.spool()).get(0);
            Probe probe = a.probe();
            assertThat(probe.ok()).isFalse();
            assertThat(probe.code()).isEqualTo("DRIVER_MISSING");
            assertThat(probe.message()).contains("definitely-not-installed-scanhelper").contains("scan-to-folder");
        }
    }

    @Test
    void testSettingsComeFromWhatTheDeviceDeclared() {
        ScanSettings s = GatewayService.safeSettings(Map.of("resolutions", List.of(150, 600), "colorModes", List.of("gray"),
                "sources", List.of("feeder")));
        assertThat(s).isEqualTo(new ScanSettings(150, "gray", "feeder", false));
        assertThat(GatewayService.safeSettings(Map.of())).isEqualTo(new ScanSettings(300, "color", "platen", false));
    }
}
