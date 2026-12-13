package com.oak.dms.scanintake;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Runs the office gateway program as a child process of this server, one per organisation that switched on "Scan from
 * this server". It talks to this same server over loopback exactly as an office gateway would, so scanning, uploads and
 * the online status all work the way they do for a remote gateway.
 *
 * <p>The child gets a minimal environment - the gateway key and nothing else - so it never sees this server's database
 * or storage secrets, and the key is passed by environment, not on the command line where {@code ps} would show it.
 * Meant for a single server node: with several nodes, each would replace the others' key.
 */
@Slf4j
@Component
public class BuiltInGatewayRunner {

    private static final long MAX_LOG_BYTES = 5L * 1024 * 1024;

    private final int port;
    private final Path home = Path.of(System.getProperty("java.io.tmpdir"), "dms-builtin-gateway");
    private final Map<UUID, Process> running = new ConcurrentHashMap<>();

    public BuiltInGatewayRunner(@Value("${server.port:8080}") int port) {
        this.port = port;
    }

    public synchronized void start(UUID gatewayId, String key, byte[] jar) throws IOException {
        stop(gatewayId);
        Path dir = home.resolve(gatewayId.toString());
        Files.createDirectories(dir.resolve("spool"));
        Path jarFile = home.resolve("scan-gateway.jar");
        if (!Files.exists(jarFile) || Files.size(jarFile) != jar.length) {
            Files.write(jarFile, jar);
        }
        Path props = dir.resolve("gateway.properties");
        Files.writeString(props, "dms.url=http://localhost:" + port + "\n"
                + "spool.dir=" + dir.resolve("spool").toString().replace('\\', '/') + "\n"
                + "max.spool.bytes=1073741824\nescl.prefer.pdf=true\npoll.interval.seconds=2\nheartbeat.interval.seconds=30\n"
                + "scan.timeout.seconds=300\n", StandardCharsets.UTF_8);
        Path logFile = dir.resolve("gateway.log");
        if (Files.exists(logFile) && Files.size(logFile) > MAX_LOG_BYTES) {
            Files.delete(logFile);
        }
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        ProcessBuilder pb = new ProcessBuilder(java, "-Xmx256m", "-jar", jarFile.toString(), props.toString());
        pb.environment().clear();
        for (String keep : new String[]{"SystemRoot", "TEMP", "TMP"}) { // Windows dev machines need these for networking
            if (System.getenv(keep) != null) {
                pb.environment().put(keep, System.getenv(keep));
            }
        }
        pb.environment().put("DMS_GATEWAY_KEY", key);
        pb.directory(dir.toFile());
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile.toFile()));
        running.put(gatewayId, pb.start());
        log.info("Built-in scan gateway {} started", gatewayId);
    }

    public synchronized void stop(UUID gatewayId) {
        Process p = running.remove(gatewayId);
        if (p != null) {
            p.destroy();
            log.info("Built-in scan gateway {} stopped", gatewayId);
        }
    }

    public boolean isRunning(UUID gatewayId) {
        Process p = running.get(gatewayId);
        return p != null && p.isAlive();
    }

    @PreDestroy
    void stopAll() {
        running.keySet().forEach(this::stop);
    }
}
