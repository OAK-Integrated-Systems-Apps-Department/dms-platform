package com.oak.dms.gateway;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PairingTest {

    private HttpServer server;
    private String url;
    private volatile String lastBody;
    private volatile int status = 200;
    private volatile String reply = "{\"gatewayId\":\"g-1\",\"label\":\"Branch\",\"key\":\"dmsgw_testkey\"}";

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/scan-gateway/pair", ex -> {
            lastBody = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] out = reply.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
        url = "http://localhost:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void aValidCodeGivesTheKey_andTheSavedSettingsLoadAsAGatewayConfig(@TempDir Path dir) throws Exception {
        Pairing.Result r = Pairing.redeem(url + "/", " k7m4-qp2x ", false);
        assertThat(lastBody).contains("\"code\":\"k7m4-qp2x\"");
        assertThat(r.key()).isEqualTo("dmsgw_testkey");
        assertThat(r.label()).isEqualTo("Branch");

        Path file = Pairing.save(dir, url, r.key(), false);
        GatewayConfig config = GatewayConfig.load(file, Map.of());
        assertThat(config.gatewayKey).isEqualTo("dmsgw_testkey");
        assertThat(config.dmsUrl).isEqualTo(url);
        assertThat(config.spoolDir).isEqualTo(dir.resolve("spool").toAbsolutePath().normalize());
        assertThat(Files.isDirectory(dir.resolve("spool"))).isTrue();
        assertThat(config.esclScanners).as("scanners come from the DMS page, not this file").isEmpty();
    }

    @Test
    void aRefusedCodeSaysSoInPlainWords() {
        status = 400;
        reply = "{\"code\":\"PAIRING_CODE_INVALID\"}";
        assertThatThrownBy(() -> Pairing.redeem(url, "AAAA-BBBB", false)).isInstanceOf(Pairing.PairingException.class)
                .hasMessageContaining("not valid");
        status = 429;
        assertThatThrownBy(() -> Pairing.redeem(url, "AAAA-BBBB", false)).hasMessageContaining("Too many");
    }

    @Test
    void anUnreachableOrNonsenseAddressIsExplained() {
        assertThatThrownBy(() -> Pairing.redeem("http://localhost:1", "AAAA-BBBB", false)).hasMessageContaining("Could not reach");
        assertThatThrownBy(() -> Pairing.redeem("not a url", "AAAA-BBBB", false)).isInstanceOf(Pairing.PairingException.class);
        assertThatThrownBy(() -> Pairing.redeem("http://dms.example.com", "AAAA-BBBB", false)).hasMessageContaining("https");
    }

    @Test
    void plainHttpToAnotherMachineIsFlaggedButLocalhostIsNot() {
        assertThat(Pairing.isInsecure("http://192.168.1.10:8080")).isTrue();
        assertThat(Pairing.isInsecure("https://dms.example.com")).isFalse();
        assertThat(Pairing.isInsecure("http://localhost:8080")).isFalse();
    }

    @Test
    void theSavedKeyIsReadableByTheOwnerOnly(@TempDir Path dir) throws Exception {
        Path file = Pairing.save(dir, "https://dms.example.com", "dmsgw_secret", false);
        var posix = Files.getFileAttributeView(file, java.nio.file.attribute.PosixFileAttributeView.class);
        if (posix != null) {
            assertThat(java.nio.file.attribute.PosixFilePermissions.toString(posix.readAttributes().permissions())).isEqualTo("rw-------");
        } else {
            var acl = Files.getFileAttributeView(file, java.nio.file.attribute.AclFileAttributeView.class).getAcl();
            assertThat(acl).as("one entry, for the owner: no inherited access for Users or Everyone").hasSize(1);
            assertThat(acl.get(0).principal()).isEqualTo(Files.getOwner(file));
        }
        assertThat(Files.readString(file)).contains("dms.gateway.key=dmsgw_secret");
    }
}
