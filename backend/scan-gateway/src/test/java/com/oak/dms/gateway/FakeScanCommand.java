package com.oak.dms.gateway;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Stand-in for a vendor scan command. Args: output behavior. */
public final class FakeScanCommand {
    private FakeScanCommand() {
    }

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args[0]);
        switch (args[1]) {
            case "ok" -> Files.write(out, "%PDF-1.4\n1 0 obj\n<< >>\nendobj\ntrailer\n<< >>\n%%EOF\n".getBytes(StandardCharsets.ISO_8859_1));
            case "partial" -> Files.write(out, "%PDF-1.4\n1 0 obj\n<< /Length 99999 >>\nstream\n".getBytes(StandardCharsets.ISO_8859_1));
            case "jpegs" -> {
                Files.write(out.resolve("p1.jpg"), FakeEscl.jpeg());
                Files.write(out.resolve("p2.jpg"), FakeEscl.jpeg());
            }
            case "jam" -> System.exit(11);
            case "sleep" -> Thread.sleep(60_000);
            default -> System.exit(1);
        }
    }
}
