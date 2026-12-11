package com.oak.dms.scanintake;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * The gateway program bundled in this DMS build, used ONLY by the built-in gateway that runs inside the server (direct
 * scanning). It is never offered to a client: customers install a native installer from
 * Administration > Scanners > Gateways (see {@link GatewayArtifactService}).
 */
@Service
public class GatewayProgram {

    static final String JAR_RESOURCE = "gateway/scan-gateway.jar";
    /** Where a developer build leaves the jar, relative to the dms-core or backend working directory. */
    private static final List<Path> DEV_JARS = List.of(Path.of("../scan-gateway/target/scan-gateway.jar"),
            Path.of("scan-gateway/target/scan-gateway.jar"), Path.of("backend/scan-gateway/target/scan-gateway.jar"));

    /** The jar's bytes; fails with a clear message when this build has no gateway program. */
    public byte[] bytes() {
        ClassPathResource bundled = new ClassPathResource(JAR_RESOURCE);
        try {
            if (bundled.exists()) {
                try (InputStream in = bundled.getInputStream()) {
                    return in.readAllBytes();
                }
            }
            for (Path p : DEV_JARS) {
                if (Files.isRegularFile(p)) {
                    return Files.readAllBytes(p);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not read the gateway program", e);
        }
        throw ScanIntakeException.conflict("GATEWAY_PROGRAM_MISSING",
                "This DMS build does not include the gateway program. Ask your administrator to rebuild it with the gateway.");
    }
}
