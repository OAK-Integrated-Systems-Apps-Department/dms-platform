package com.oak.dms.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.Map;

/**
 * Connecting a new gateway with a pairing code from the DMS Scanners page: the code is exchanged for the gateway's key
 * and the settings are saved in the user's own folder, so nobody copies a key or edits a file.
 */
final class Pairing {

    record Result(String gatewayId, String label, String key) {
    }

    /** Raised with a message fit to show the person typing the code. */
    static final class PairingException extends Exception {
        PairingException(String message) {
            super(message);
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private Pairing() {
    }

    /** True for plain http to another machine: the code and key would travel unencrypted. */
    static boolean isInsecure(String dmsUrl) {
        try {
            URI u = URI.create(dmsUrl.strip());
            String h = u.getHost() == null ? "" : u.getHost().toLowerCase();
            return "http".equalsIgnoreCase(u.getScheme()) && !(h.equals("localhost") || h.equals("127.0.0.1") || h.equals("::1") || h.equals("[::1]"));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    static Result redeem(String dmsUrl, String code, boolean allowInsecure) throws PairingException {
        String base;
        try {
            base = GatewayConfig.validateUrl(dmsUrl.strip(), allowInsecure);
        } catch (ConfigException e) {
            throw new PairingException(e.getMessage().replace("dms.url", "The DMS address"));
        }
        try {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/scan-gateway/pair"))
                    .timeout(Duration.ofSeconds(30)).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(Map.of("code", code.strip())))).build(),
                    HttpResponse.BodyHandlers.ofString());
            JsonNode n = JSON.readTree(r.body().isBlank() ? "{}" : r.body());
            if (r.statusCode() == 200 && n.hasNonNull("key")) {
                return new Result(n.path("gatewayId").asText(), n.path("label").asText("Office gateway"), n.get("key").asText());
            }
            if (r.statusCode() == 429) {
                throw new PairingException("Too many wrong codes. Wait a few minutes and try again.");
            }
            if (r.statusCode() == 400 || r.statusCode() == 404) {
                throw new PairingException("That code is not valid. It may have expired or been used - ask for a new one on the DMS Scanners page.");
            }
            throw new PairingException("DMS answered with an unexpected error (" + r.statusCode() + "). Check the address.");
        } catch (IOException e) {
            throw new PairingException("Could not reach DMS at " + base + ". Check the address and your network.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PairingException("Cancelled.");
        }
    }

    /** Writes gateway.properties (with the key) into {@code dir}, readable by this user only where the OS allows. */
    static Path save(Path dir, String dmsUrl, String key, boolean allowInsecure) throws IOException {
        Files.createDirectories(dir.resolve("spool"));
        String base = GatewayConfig.validateUrl(dmsUrl.strip(), allowInsecure);
        String text = "# Written by the DMS gateway app when it was paired. Scanners are managed on the DMS Scanners page.\n"
                + "dms.url=" + base + "\n"
                + "dms.gateway.key=" + key + "\n"
                + (allowInsecure && isInsecure(base) ? "dms.allow.insecure=true\n" : "")
                + "spool.dir=" + dir.resolve("spool").toString().replace('\\', '/') + "\n"
                + "max.spool.bytes=5368709120\nescl.prefer.pdf=true\npoll.interval.seconds=2\nheartbeat.interval.seconds=30\n"
                + "scan.timeout.seconds=300\n";
        Path file = dir.resolve("gateway.properties");
        Files.writeString(file, text, StandardCharsets.UTF_8);
        restrictToOwner(file);
        return file;
    }

    /** Only the current user may read the file: mode 600 where there are POSIX permissions, an owner-only ACL on Windows. */
    static void restrictToOwner(Path file) throws IOException {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
            return;
        } catch (UnsupportedOperationException notPosix) {
            // fall through to the ACL
        }
        java.nio.file.attribute.AclFileAttributeView acl = Files.getFileAttributeView(file, java.nio.file.attribute.AclFileAttributeView.class);
        if (acl == null) {
            return;
        }
        java.nio.file.attribute.UserPrincipal owner = Files.getOwner(file);
        acl.setAcl(java.util.List.of(java.nio.file.attribute.AclEntry.newBuilder()
                .setType(java.nio.file.attribute.AclEntryType.ALLOW).setPrincipal(owner)
                .setPermissions(java.util.EnumSet.of(java.nio.file.attribute.AclEntryPermission.READ_DATA,
                        java.nio.file.attribute.AclEntryPermission.WRITE_DATA, java.nio.file.attribute.AclEntryPermission.APPEND_DATA,
                        java.nio.file.attribute.AclEntryPermission.READ_ATTRIBUTES, java.nio.file.attribute.AclEntryPermission.WRITE_ATTRIBUTES,
                        java.nio.file.attribute.AclEntryPermission.READ_NAMED_ATTRS, java.nio.file.attribute.AclEntryPermission.WRITE_NAMED_ATTRS,
                        java.nio.file.attribute.AclEntryPermission.READ_ACL, java.nio.file.attribute.AclEntryPermission.WRITE_ACL,
                        java.nio.file.attribute.AclEntryPermission.DELETE, java.nio.file.attribute.AclEntryPermission.SYNCHRONIZE))
                .build()));
    }
}
