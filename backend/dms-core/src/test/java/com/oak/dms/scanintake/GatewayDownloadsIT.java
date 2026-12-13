package com.oak.dms.scanintake;

import com.oak.dms.user.User;
import com.oak.dms.workflow.support.WorkflowApiSupport;
import com.oak.dms.workflow.support.WorkflowFixtures;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The gateway packages offered for download: only verified files, byte-exact, to those who may manage scanners, with the
 * download audited and the gateway's reported version visible on the page.
 */
@SpringBootTest
@Import(WorkflowFixtures.class)
class GatewayDownloadsIT extends WorkflowApiSupport {

    private static final String BASE = "/api/v1/admin/scanning";
    private static final Path artifacts = tempFolder();
    private static final byte[] MSI = "pretend this is an msi installer".repeat(2000).getBytes(StandardCharsets.UTF_8);
    private static final byte[] DEB = "pretend this is a deb package".repeat(500).getBytes(StandardCharsets.UTF_8);

    private static final byte[] PORTABLE = "a portable package that used to be offered".getBytes(StandardCharsets.UTF_8);
    private static final List<String> LEGACY = List.of("DMS-Gateway-2.0.0-windows.zip", "DMS-Gateway-2.0.0-linux-x64.tar.gz",
            "dms-scan-gateway-2.0.0.jar", "Install-DMS-Gateway.cmd");

    private static String legacyEntries() throws Exception {
        String[][] meta = {{"windows", "x64", "zip"}, {"linux", "x64", "tar.gz"}, {"any", "any", "jar"}, {"windows", "x64", "cmd"}};
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < LEGACY.size(); i++) {
            b.append(entry(LEGACY.get(i), meta[i][0], meta[i][1], meta[i][2], sha(PORTABLE), PORTABLE.length)).append(',');
        }
        return b.toString();
    }

    private static Path tempFolder() {
        try {
            return Files.createTempDirectory("dms-gateway-artifacts-it");
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void folder(DynamicPropertyRegistry registry) {
        registry.add("dms.scanintake.gateway-artifacts-dir", () -> artifacts.toString());
    }

    private UUID tenantId;
    private User admin;
    private User manager;
    private User staff;

    private static String sha(byte[] b) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    }

    private static String entry(String file, String os, String arch, String kind, String sha, long size) {
        return "{\"file\":\"" + file + "\",\"os\":\"" + os + "\",\"arch\":\"" + arch + "\",\"kind\":\"" + kind
                + "\",\"sha256\":\"" + sha + "\",\"size\":" + size + "}";
    }

    @BeforeAll
    static void release() throws Exception {
        Files.write(artifacts.resolve("DMS-Gateway-2.0.0-windows.msi"), MSI);
        Files.write(artifacts.resolve("DMS-Gateway-2.0.0-linux-x64.deb"), DEB);
        Files.writeString(artifacts.resolve("DMS-Gateway-2.0.0-macos-arm64.pkg"), "this file was changed after the release");
        for (String portable : LEGACY) { // present, listed and with the right checksum - and still never offered
            Files.write(artifacts.resolve(portable), PORTABLE);
        }
        Files.writeString(artifacts.resolve("secret.txt"), "not a gateway package");
        String manifest = "{\"version\":\"2.0.0\",\"files\":[" + legacyEntries() + String.join(",",
                entry("DMS-Gateway-2.0.0-windows.msi", "windows", "x64", "msi", sha(MSI), MSI.length),
                entry("DMS-Gateway-2.0.0-linux-x64.deb", "linux", "x64", "deb", sha(DEB), DEB.length),
                // listed, but the file no longer matches the checksum: must never be offered
                entry("DMS-Gateway-2.0.0-macos-arm64.pkg", "macos", "arm64", "pkg", "0".repeat(64), 10),
                // listed, but the file does not exist
                entry("DMS-Gateway-2.0.0-macos-x64.pkg", "macos", "x64", "pkg", "1".repeat(64), 10),
                // not a name, an os, or a place a package may come from
                entry("../secret.txt", "linux", "x64", "txt", sha("x".getBytes()), 1),
                entry("secret.txt", "plan9", "x64", "txt", sha("x".getBytes()), 1),
                entry("sub/dir.msi", "windows", "x64", "msi", sha("x".getBytes()), 1)) + "]}";
        Files.writeString(artifacts.resolve("gateway-manifest.json"), manifest);
    }

    @BeforeEach
    void world() {
        tenantId = fx.tenant();
        admin = fx.user(tenantId, "Admin");
        manager = fx.user(tenantId, "Manager");
        staff = fx.user(tenantId, "Staff");
        fx.role(tenantId, "Scanner managers " + UUID.randomUUID(), new String[]{"scan.scanners.manage"}, manager);
        fx.role(tenantId, "Staff " + UUID.randomUUID(), new String[]{"docm.documents.view"}, staff);
    }

    private MockHttpServletResponse download(String id, org.springframework.test.web.servlet.request.RequestPostProcessor who) throws Exception {
        var request = get(BASE + "/gateway-downloads/" + id);
        return mvc.perform(who == null ? request : request.with(who)).andReturn().getResponse();
    }

    @Test
    void onlyVerifiedFilesAreListed_withVersionSizeSystemAndChecksum() throws Exception {
        JsonNode list = call(get(BASE + "/gateway-downloads"), fx.tenantAdminJwtFor(admin), null, 200);
        assertThat(list.get("version").asString()).isEqualTo("2.0.0");
        assertThat(list.get("available").asBoolean()).isTrue();
        assertThat(list.get("packages")).as("the tampered, missing, badly named and portable entries are left out").hasSize(2);
        JsonNode msi = null;
        for (JsonNode p : list.get("packages")) {
            if (p.get("os").asString().equals("windows")) {
                msi = p;
            }
        }
        assertThat(msi).isNotNull();
        assertThat(msi.get("id").asString()).isEqualTo("DMS-Gateway-2.0.0-windows.msi");
        assertThat(msi.get("kind").asString()).isEqualTo("msi");
        assertThat(msi.get("arch").asString()).isEqualTo("x64");
        assertThat(msi.get("sizeBytes").asLong()).isEqualTo(MSI.length);
        assertThat(msi.get("sha256").asString()).isEqualTo(sha(MSI));
        assertThat(msi.get("bundlesJava").asBoolean()).isTrue();
        assertThat(list.toString()).as("no server paths leak").doesNotContain(artifacts.toString());
    }

    @Test
    void aDownloadIsTheExactFile_withItsChecksum_andIsAudited() throws Exception {
        MockHttpServletResponse r = download("DMS-Gateway-2.0.0-windows.msi", fx.tenantAdminJwtFor(admin));
        assertThat(r.getStatus()).isEqualTo(200);
        assertThat(r.getContentAsByteArray()).isEqualTo(MSI);
        assertThat(r.getHeader("X-Content-SHA256")).isEqualTo(sha(MSI));
        assertThat(r.getHeader("Content-Disposition")).contains("attachment").contains("DMS-Gateway-2.0.0-windows.msi");
        assertThat(r.getHeader("Cache-Control")).contains("no-store");
        assertThat(r.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(r.getContentType()).startsWith(MediaType.APPLICATION_OCTET_STREAM_VALUE);
        assertThat(fx.count("select count(*) from audit_events where tenant_id = ? and action = 'SCAN_GATEWAY_DOWNLOADED'", tenantId)).isEqualTo(1);
        String detail = fx.jdbc().queryForObject("select cast(new_value as text) from audit_events where tenant_id = ? and action = 'SCAN_GATEWAY_DOWNLOADED'",
                String.class, tenantId);
        assertThat(detail).contains("DMS-Gateway-2.0.0-windows.msi").contains("2.0.0");
    }

    @Test
    void nothingOutsideTheVerifiedListCanBeFetched() throws Exception {
        for (String id : List.of("DMS-Gateway-2.0.0-macos-arm64.pkg", "DMS-Gateway-2.0.0-macos-x64.pkg", "secret.txt", "DMS-Gateway-2.0.0-windows.zip",
                "DMS-Gateway-2.0.0-linux-x64.tar.gz", "dms-scan-gateway-2.0.0.jar", "Install-DMS-Gateway.cmd",
                "gateway-manifest.json", "..%2Fsecret.txt", "%2e%2e%2fsecret.txt", "..%5Csecret.txt", "does-not-exist.msi", "scan-gateway.jar")) {
            int status = download(id, fx.tenantAdminJwtFor(admin)).getStatus();
            assertThat(status).as(id).isIn(400, 404);
        }
        assertThat(fx.count("select count(*) from audit_events where tenant_id = ? and action = 'SCAN_GATEWAY_DOWNLOADED'", tenantId)).isZero();
    }

    @Test
    void onlyTenantAdministratorsMayDownload_managersStaffAndStrangersAreRefused() throws Exception {
        assertThat(download("DMS-Gateway-2.0.0-windows.msi", fx.jwtFor(staff)).getStatus()).isEqualTo(403);
        assertThat(download("DMS-Gateway-2.0.0-windows.msi", null).getStatus()).isIn(401, 403);
        assertThat(mvc.perform(get(BASE + "/gateway-downloads").with(fx.jwtFor(staff))).andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(mvc.perform(get(BASE + "/gateway-downloads")).andReturn().getResponse().getStatus()).isIn(401, 403);
        assertThat(download("DMS-Gateway-2.0.0-windows.msi", fx.tenantAdminJwtFor(admin)).getStatus()).isEqualTo(200);
        // Same rule as pairing, key rotation and removal: holding scan.scanners.manage alone is not enough to fetch gateways.
        assertThat(download("DMS-Gateway-2.0.0-linux-x64.deb", fx.jwtFor(manager)).getStatus()).isEqualTo(403);
        assertThat(mvc.perform(get(BASE + "/gateway-downloads").with(fx.jwtFor(manager))).andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(fx.count("select count(*) from audit_events where tenant_id = ? and action = 'SCAN_GATEWAY_DOWNLOADED'", tenantId)).as("only the admin's one download").isEqualTo(1);
    }

    @Test
    void theLegacyDownloadsAreGone_noScriptNoJarNoVersionEndpoint() throws Exception {
        var admin = fx.tenantAdminJwtFor(this.admin);
        int setup = mvc.perform(post(BASE + "/gateways/setup-package").with(admin).contentType("application/json")
                .content("{\"dmsUrl\":\"https://dms.example.com\"}")).andReturn().getResponse().getStatus();
        assertThat(setup).as("the one-file Windows installer endpoint").isIn(404, 405);
        assertThat(mvc.perform(get(BASE + "/gateway-info").with(admin)).andReturn().getResponse().getStatus()).isEqualTo(404);
        // the gateway program is no longer served to anyone, not even with a valid key
        assertThat(mvc.perform(get("/api/v1/scan-gateway/program")).andReturn().getResponse().getStatus()).isIn(401, 403, 404);
        assertThat(mvc.perform(get("/api/v1/scan-gateway/program").header("X-Gateway-Key", "dmsgw_" + "a".repeat(40)))
                .andReturn().getResponse().getStatus()).isIn(401, 403, 404);
    }

    @Test
    void theFilesCarryNoTenantData_andEachDownloadIsAuditedInTheDownloadersOwnOrganisation() throws Exception {
        UUID other = fx.tenant();
        User otherAdmin = fx.user(other, "Zed");
        assertThat(download("DMS-Gateway-2.0.0-windows.msi", fx.tenantAdminJwtFor(otherAdmin)).getContentAsByteArray()).isEqualTo(MSI);
        assertThat(fx.count("select count(*) from audit_events where tenant_id = ? and action = 'SCAN_GATEWAY_DOWNLOADED'", other)).isEqualTo(1);
        assertThat(fx.count("select count(*) from audit_events where tenant_id = ? and action = 'SCAN_GATEWAY_DOWNLOADED'", tenantId)).isZero();
    }

    @Test
    void aGatewayReportsItsVersionAndSystem_andOnlyItsOwnOrganisationSeesIt() throws Exception {
        JsonNode reg = call(post(BASE + "/gateways"), fx.tenantAdminJwtFor(admin), Map.of("label", "HQ gateway"), 201);
        String key = reg.get("key").asString();
        var beat = post("/api/v1/scan-gateway/heartbeat").header("X-Gateway-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content("{\"scanners\":[],\"version\":\"1.9.0\",\"os\":\"windows\"}");
        assertThat(mvc.perform(beat).andReturn().getResponse().getStatus()).isEqualTo(200);
        JsonNode mine = call(get(BASE + "/gateways"), fx.tenantAdminJwtFor(admin), null, 200).get(0);
        assertThat(mine.get("gatewayVersion").asString()).isEqualTo("1.9.0");
        assertThat(mine.get("gatewayOs").asString()).isEqualTo("windows");

        // an older gateway that sends neither is still accepted
        var old = post("/api/v1/scan-gateway/heartbeat").header("X-Gateway-Key", key).contentType(MediaType.APPLICATION_JSON).content("{\"scanners\":[]}");
        assertThat(mvc.perform(old).andReturn().getResponse().getStatus()).isEqualTo(200);

        UUID other = fx.tenant();
        User otherAdmin = fx.user(other, "Zed");
        assertThat(call(get(BASE + "/gateways"), fx.tenantAdminJwtFor(otherAdmin), null, 200)).isEmpty();
        // absurd values are refused rather than stored
        var huge = post("/api/v1/scan-gateway/heartbeat").header("X-Gateway-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content("{\"scanners\":[],\"version\":\"" + "9".repeat(500) + "\"}");
        assertThat(mvc.perform(huge).andReturn().getResponse().getStatus()).isEqualTo(400);
    }
}
