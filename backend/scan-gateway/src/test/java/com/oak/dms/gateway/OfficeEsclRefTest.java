package com.oak.dms.gateway;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Which scanners the DMS may point the gateway at without them being in the configuration file. */
class OfficeEsclRefTest {

    @Test
    void anOfficeAddressWithTheEsclPathIsAccepted() {
        assertThat(GatewayService.isOfficeEsclRef("escl", "http://192.168.1.50/eSCL")).isTrue();
        assertThat(GatewayService.isOfficeEsclRef("escl", "http://10.0.0.7:8080/eSCL")).isTrue();
        assertThat(GatewayService.isOfficeEsclRef("escl", "https://172.20.4.9/eSCL/")).isTrue();
    }

    @Test
    void anythingElseIsRefused() {
        assertThat(GatewayService.isOfficeEsclRef("escl", "http://8.8.8.8/eSCL")).as("public address").isFalse();
        assertThat(GatewayService.isOfficeEsclRef("escl", "http://172.32.0.1/eSCL")).as("just outside 172.16/12").isFalse();
        assertThat(GatewayService.isOfficeEsclRef("escl", "http://127.0.0.1/eSCL")).as("this machine").isFalse();
        assertThat(GatewayService.isOfficeEsclRef("escl", "http://169.254.169.254/eSCL")).as("link-local").isFalse();
        assertThat(GatewayService.isOfficeEsclRef("escl", "http://printer.example.com/eSCL")).as("a name, not an address").isFalse();
        assertThat(GatewayService.isOfficeEsclRef("escl", "http://192.168.1.50/admin")).as("another path").isFalse();
        assertThat(GatewayService.isOfficeEsclRef("escl", "http://user:pw@192.168.1.50/eSCL")).as("credentials").isFalse();
        assertThat(GatewayService.isOfficeEsclRef("escl", "file://192.168.1.50/eSCL")).as("scheme").isFalse();
        assertThat(GatewayService.isOfficeEsclRef("twain", "http://192.168.1.50/eSCL")).as("other adapter").isFalse();
        assertThat(GatewayService.isOfficeEsclRef("escl", null)).isFalse();
    }
}
