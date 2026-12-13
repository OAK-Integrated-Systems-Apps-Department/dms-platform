package com.oak.dms.gateway;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GatewayConfigTest {
    private static Properties base(String url) {
        Properties p = new Properties();
        p.setProperty("dms.url", url);
        p.setProperty("dms.gateway.key", "dmsgw_x");
        p.setProperty("spool.dir", "spool");
        return p;
    }

    @Test
    void httpsIsRequiredExceptForLocalhostOrExplicitOptOut() {
        assertThatThrownBy(() -> new GatewayConfig(base("http://dms.example.com"), Map.of())).isInstanceOf(ConfigException.class)
                .hasMessageContaining("https");
        assertThat(new GatewayConfig(base("https://dms.example.com/"), Map.of()).dmsUrl).isEqualTo("https://dms.example.com");
        assertThat(new GatewayConfig(base("http://localhost:8080"), Map.of()).dmsUrl).isEqualTo("http://localhost:8080");
        assertThat(new GatewayConfig(base("http://127.0.0.1:8080"), Map.of()).dmsUrl).isEqualTo("http://127.0.0.1:8080");
        Properties insecure = base("http://10.0.0.5:8080");
        insecure.setProperty("dms.allow.insecure", "true");
        assertThat(new GatewayConfig(insecure, Map.of()).dmsUrl).isEqualTo("http://10.0.0.5:8080");
    }

    @Test
    void keyComesFromEnvironmentFirstAndIsRequired() {
        Properties p = base("https://dms.example.com");
        assertThat(new GatewayConfig(p, Map.of("DMS_GATEWAY_KEY", "dmsgw_env")).gatewayKey).isEqualTo("dmsgw_env");
        p.remove("dms.gateway.key");
        assertThatThrownBy(() -> new GatewayConfig(p, Map.of())).isInstanceOf(ConfigException.class);
    }

    @Test
    void parsesScannersWatchesAndUsbAdapters() {
        Properties p = base("https://dms.example.com");
        p.setProperty("escl.scanners", "Front|http://10.0.0.7:80/eSCL, Back|https://10.0.0.8/eSCL/");
        p.setProperty("watch.1.label", "Finance Vendor Export");
        p.setProperty("watch.1.dir", "exports/finance");
        p.setProperty("watch.1.stable.seconds", "5");
        p.setProperty("usb.adapters", "desk");
        p.setProperty("usb.desk.type", "sane");
        p.setProperty("usb.desk.device", "epson2:libusb:001:004");
        p.setProperty("usb.desk.command", "scan.sh {device} {output}");
        GatewayConfig c = new GatewayConfig(p, Map.of());
        assertThat(c.esclScanners).extracting(GatewayConfig.EsclScanner::baseUrl).containsExactly("http://10.0.0.7:80/eSCL", "https://10.0.0.8/eSCL");
        assertThat(c.watches).hasSize(1);
        assertThat(c.watches.get(0).stableFor().toSeconds()).isEqualTo(5);
        assertThat(c.usbAdapters.get(0).resolutions()).containsExactly(300);
    }

    @Test
    void discoveryIsNotSupportedInThisVersion() {
        Properties p = base("https://dms.example.com");
        p.setProperty("escl.discovery", "true");
        assertThatThrownBy(() -> new GatewayConfig(p, Map.of())).isInstanceOf(ConfigException.class);
    }
}
