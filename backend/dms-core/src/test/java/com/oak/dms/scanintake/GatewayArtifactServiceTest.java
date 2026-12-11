package com.oak.dms.scanintake;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayArtifactServiceTest {

    private static String sha(byte[] b) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    }

    /** Writes a file with real content and returns its manifest entry (so only the entry's claims can be wrong). */
    private static String entry(Path dir, String file, String os, String arch, String kind) throws Exception {
        byte[] data = ("content of " + file).getBytes();
        Files.write(dir.resolve(file), data);
        return "{\"file\":\"" + file + "\",\"os\":\"" + os + "\",\"arch\":\"" + arch + "\",\"kind\":\"" + kind
                + "\",\"sha256\":\"" + sha(data) + "\",\"size\":" + data.length + "}";
    }

    private static GatewayArtifactService serviceFor(Path dir, String... entries) throws Exception {
        Files.writeString(dir.resolve("gateway-manifest.json"), "{\"version\":\"1.0.0\",\"files\":[" + String.join(",", entries) + "]}");
        return new GatewayArtifactService(dir.toString(), new ObjectMapper());
    }

    private static List<String> offered(GatewayArtifactService s) {
        return s.list().packages().stream().map(ScanDtos.GatewayPackage::id).collect(Collectors.toList());
    }

    @Test
    void withNothingToOfferTheListIsEmptyAndSaysUnavailable_notAnError(@TempDir Path dir) {
        var downloads = new GatewayArtifactService(dir.toString(), new ObjectMapper()).list();
        assertThat(downloads.available()).isFalse();
        assertThat(downloads.packages()).isEmpty();
    }

    @Test
    void noFolderConfiguredIsJustUnavailable_thereIsNoBundledFallback() {
        var service = new GatewayArtifactService("", new ObjectMapper());
        assertThat(service.list().available()).isFalse();
        assertThat(service.list().packages()).isEmpty();
        assertThat(service.open("scan-gateway.jar")).isEmpty();
        assertThat(service.open("anything")).isEmpty();
    }

    @Test
    void everyNativeInstallerIsOffered_eachWithItsOwnJava(@TempDir Path dir) throws Exception {
        var service = serviceFor(dir,
                entry(dir, "DMS-Gateway-1.0.0-windows.msi", "windows", "x64", "msi"),
                entry(dir, "DMS-Gateway-1.0.0-linux-x64.deb", "linux", "x64", "deb"),
                entry(dir, "DMS-Gateway-1.0.0-linux-x64.rpm", "linux", "x64", "rpm"),
                entry(dir, "DMS-Gateway-1.0.0-macos-x64.pkg", "macos", "x64", "pkg"),
                entry(dir, "DMS-Gateway-1.0.0-macos-arm64.pkg", "macos", "arm64", "pkg"));
        assertThat(offered(service)).containsExactlyInAnyOrder("DMS-Gateway-1.0.0-windows.msi", "DMS-Gateway-1.0.0-linux-x64.deb",
                "DMS-Gateway-1.0.0-linux-x64.rpm", "DMS-Gateway-1.0.0-macos-x64.pkg", "DMS-Gateway-1.0.0-macos-arm64.pkg");
        assertThat(service.list().packages()).allMatch(ScanDtos.GatewayPackage::bundlesJava);
    }

    @Test
    void portablePackagesAreNeverOffered_evenWithAValidChecksum(@TempDir Path dir) throws Exception {
        var service = serviceFor(dir,
                entry(dir, "DMS-Gateway-1.0.0-windows.zip", "windows", "x64", "zip"),
                entry(dir, "DMS-Gateway-1.0.0-linux-x64.tar.gz", "linux", "x64", "tar.gz"),
                entry(dir, "dms-scan-gateway-1.0.0.jar", "any", "any", "jar"),
                entry(dir, "Install-DMS-Gateway.cmd", "windows", "x64", "cmd"),
                entry(dir, "setup.exe", "windows", "x64", "exe"),
                entry(dir, "DMS-Gateway-1.0.0-windows.msi", "windows", "x64", "msi"));
        assertThat(offered(service)).containsExactly("DMS-Gateway-1.0.0-windows.msi");
        assertThat(service.open("DMS-Gateway-1.0.0-windows.zip")).isEmpty();
        assertThat(service.open("dms-scan-gateway-1.0.0.jar")).isEmpty();
        assertThat(service.open("Install-DMS-Gateway.cmd")).isEmpty();
    }

    @Test
    void aKindMustMatchItsExtension_itsSystem_andItsCpu(@TempDir Path dir) throws Exception {
        var service = serviceFor(dir,
                entry(dir, "DMS-Gateway-1.0.0-windows.zip", "windows", "x64", "msi"),      // says msi, is a zip
                entry(dir, "DMS-Gateway-1.0.0-linux-x64.rpm", "windows", "x64", "rpm"),    // an rpm cannot be for Windows
                entry(dir, "DMS-Gateway-1.0.0-macos-x64.deb", "macos", "x64", "deb"),      // a deb cannot be for macOS
                entry(dir, "DMS-Gateway-1.0.0-windows-arm64.msi", "windows", "arm64", "msi"), // no Windows ARM build
                entry(dir, "DMS-Gateway-1.0.0-linux-arm64.deb", "linux", "arm64", "deb"),  // no Linux ARM build
                entry(dir, "DMS-Gateway-1.0.0-macos-riscv.pkg", "macos", "riscv", "pkg"),
                entry(dir, "DMS-Gateway-1.0.0-macos-arm64.pkg", "macos", "arm64", "pkg"));
        assertThat(offered(service)).containsExactly("DMS-Gateway-1.0.0-macos-arm64.pkg");
    }

    @Test
    void aTamperedFileIsNotOffered(@TempDir Path dir) throws Exception {
        String good = entry(dir, "DMS-Gateway-1.0.0-windows.msi", "windows", "x64", "msi");
        Files.writeString(dir.resolve("DMS-Gateway-1.0.0-windows.msi"), "changed after the manifest was written");
        assertThat(offered(serviceFor(dir, good))).isEmpty();
    }

    @Test
    void aSymlinkedFileIsNeverOffered(@TempDir Path dir, @TempDir Path elsewhere) throws Exception {
        Path real = Files.writeString(elsewhere.resolve("real.msi"), "data");
        try {
            Files.createSymbolicLink(dir.resolve("DMS-Gateway-1.0.0-windows.msi"), real);
        } catch (UnsupportedOperationException | java.io.IOException | SecurityException cannotLink) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "no permission to create symbolic links on this machine");
        }
        Files.writeString(dir.resolve("gateway-manifest.json"), "{\"version\":\"1.0.0\",\"files\":[{\"file\":\"DMS-Gateway-1.0.0-windows.msi\","
                + "\"os\":\"windows\",\"arch\":\"x64\",\"kind\":\"msi\",\"sha256\":\"" + sha("data".getBytes()) + "\",\"size\":4}]}");
        assertThat(new GatewayArtifactService(dir.toString(), new ObjectMapper()).list().packages()).isEmpty();
    }
}
