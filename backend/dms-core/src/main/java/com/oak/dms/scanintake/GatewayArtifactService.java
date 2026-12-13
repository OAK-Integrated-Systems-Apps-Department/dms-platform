package com.oak.dms.scanintake;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oak.dms.scanintake.ScanDtos.GatewayDownloads;
import com.oak.dms.scanintake.ScanDtos.GatewayPackage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * The gateway packages this DMS hands out, so an administrator never has to visit GitHub or install Java.
 *
 * <p>The deployment places the release files in {@code dms.scanintake.gateway-artifacts-dir} next to the
 * {@code gateway-manifest.json} the release workflow produced (see {@code gateway-release.yml} and the deployment notes in
 * the scanner guide). The DMS - not the browser - is what talks to that storage, so no repository credential or token ever
 * reaches a client. A file is offered only when it is listed in the manifest, has a safe name, sits inside that folder and
 * its real SHA-256 equals the one the manifest states; anything else is left out and logged.
 *
 * <p>Only native installers are ever offered, each with its own Java runtime: {@code msi} (Windows), {@code deb} and
 * {@code rpm} (Linux) and {@code pkg} (macOS). A zip, tar.gz, jar, script or any other kind in the manifest is ignored,
 * and there is no fallback: with no folder, no manifest or nothing that verifies, the list is simply empty.
 */
@Slf4j
@Service
public class GatewayArtifactService {

    static final String MANIFEST = "gateway-manifest.json";
    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,119}");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    /** What an installer kind is allowed to be: the system it installs on and the CPUs it was built for. */
    private record Native(String os, Set<String> arches) {
    }

    private static final Map<String, Native> NATIVE = Map.of(
            "msi", new Native("windows", Set.of("x64")),
            "deb", new Native("linux", Set.of("x64")),
            "rpm", new Native("linux", Set.of("x64")),
            "pkg", new Native("macos", Set.of("x64", "arm64")));

    private final Path dir;
    private final ObjectMapper json;
    /** file -> what was hashed (size, modified) and the digest, so a large file is hashed once, not per page view. */
    private final Map<Path, Hashed> hashes = new ConcurrentHashMap<>();

    private record Hashed(long size, long modified, String sha256) {
    }

    /** A file ready to stream. */
    public record Artifact(String filename, long size, String sha256, Resource resource, String version) {
    }

    public GatewayArtifactService(@Value("${dms.scanintake.gateway-artifacts-dir:}") String artifactsDir, ObjectMapper json) {
        this.dir = artifactsDir == null || artifactsDir.isBlank() ? null : Path.of(artifactsDir.strip()).toAbsolutePath().normalize();
        this.json = json;
    }

    public GatewayDownloads list() {
        Listing l = load();
        return new GatewayDownloads(l.version, "none", !l.packages.isEmpty(), l.packages);
    }

    /** The file called {@code id} if (and only if) it is in the current, verified list. */
    public Optional<Artifact> open(String id) {
        Listing l = load();
        return l.packages.stream().filter(p -> p.id().equals(id)).findFirst().map(p -> {
            Resource r = l.resources.get(p.id());
            return new Artifact(p.id(), p.sizeBytes(), p.sha256(), r, l.version);
        });
    }

    private record Listing(String version, List<GatewayPackage> packages, Map<String, Resource> resources) {
    }

    private Listing load() {
        List<GatewayPackage> out = new ArrayList<>();
        Map<String, Resource> res = new java.util.HashMap<>();
        String version = null;
        if (dir != null && Files.isRegularFile(dir.resolve(MANIFEST))) {
            try {
                JsonNode m = json.readTree(Files.readAllBytes(dir.resolve(MANIFEST)));
                version = text(m.path("version"));
                for (JsonNode f : m.path("files")) {
                    GatewayPackage p = verified(f, res);
                    if (p != null) {
                        out.add(p);
                    }
                }
            } catch (IOException | RuntimeException e) {
                log.error("Gateway manifest {} could not be read: {}", dir.resolve(MANIFEST), e.getMessage());
                out.clear();
                res.clear();
            }
        }
        out.sort(java.util.Comparator.comparing(GatewayPackage::os).thenComparing(GatewayPackage::kind).thenComparing(GatewayPackage::id));
        return new Listing(version, List.copyOf(out), res);
    }

    private GatewayPackage verified(JsonNode f, Map<String, Resource> res) {
        String name = text(f.path("file"));
        String os = lower(f.path("os"));
        String arch = lower(f.path("arch"));
        String kind = lower(f.path("kind"));
        String sha = lower(f.path("sha256"));
        Native allowed = kind == null ? null : NATIVE.get(kind);
        if (name == null || !SAFE_NAME.matcher(name).matches() || allowed == null || !allowed.os().equals(os)
                || arch == null || !allowed.arches().contains(arch) || !name.endsWith("." + kind)
                || sha == null || !SHA256.matcher(sha).matches()) {
            log.warn("Gateway manifest entry skipped (not a native installer, or not valid): {}", name);
            return null;
        }
        Path file = dir.resolve(name).normalize();
        if (!file.startsWith(dir) || !file.getParent().equals(dir) || !Files.isRegularFile(file) || Files.isSymbolicLink(file)) {
            log.warn("Gateway package {} is listed but not available in {}", name, dir);
            return null;
        }
        try {
            long size = Files.size(file);
            String actual = sha256(file, size);
            if (!actual.equals(sha)) {
                log.error("Gateway package {} does not match its checksum in the manifest; it is NOT offered", name);
                return null;
            }
            res.put(name, new FileSystemResource(file));
            return new GatewayPackage(name, os, arch, kind, size, actual, true);
        } catch (IOException e) {
            log.warn("Gateway package {} could not be read: {}", name, e.getMessage());
            return null;
        }
    }

    private String sha256(Path file, long size) throws IOException {
        long modified = Files.getLastModifiedTime(file).toMillis();
        Hashed known = hashes.get(file);
        if (known != null && known.size == size && known.modified == modified) {
            return known.sha256;
        }
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), MessageDigest.getInstance("SHA-256"))) {
            in.transferTo(java.io.OutputStream.nullOutputStream());
            String hex = HexFormat.of().formatHex(((DigestInputStream) in).getMessageDigest().digest());
            hashes.put(file, new Hashed(size, modified, hex));
            return hex;
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String text(JsonNode n) {
        return n.isTextual() && !n.asText().isBlank() ? n.asText().strip() : null;
    }

    private static String lower(JsonNode n) {
        String t = text(n);
        return t == null ? null : t.toLowerCase(Locale.ROOT);
    }
}
