package com.oak.dms.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Drives a USB scanner through an administrator-configured external command (SANE scripts, a NAPS2 CLI, a hardware-specific
 * .NET helper ...). The command template is split into argv items once, at construction; placeholders are replaced inside
 * those items, never through a shell. Only {device} {resolution} {colorMode} {source} {duplex} {output} exist, and each
 * value is checked against what the scanner declared before anything is started.
 *
 * <p>The command must leave a complete PDF at {output} (output.kind=pdf) or JPEG pages in the directory {output}
 * (output.kind=jpeg-dir). Exit code 0 is success; 10 feeder empty, 11 paper jam, 12 device busy, 13 device unreachable.
 */
public class CommandScannerAdapter implements ScannerAdapter {
    private static final Logger log = LoggerFactory.getLogger(CommandScannerAdapter.class);
    static final List<String> PLACEHOLDERS = List.of("device", "resolution", "colorMode", "source", "duplex", "output");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([A-Za-z]+)\\}");
    private static final Pattern SAFE_WORD = Pattern.compile("[A-Za-z0-9_.-]{1,40}");
    private static final Pattern SAFE_DEVICE = Pattern.compile("[A-Za-z0-9_.:/@\\\\ ()+,=-]{1,300}");

    private final GatewayConfig.UsbSpec spec;
    private final List<String> argv;
    private final Path scratch;

    public CommandScannerAdapter(GatewayConfig.UsbSpec spec, Path scratchDir) {
        this.spec = spec;
        this.scratch = scratchDir;
        this.argv = tokenize(spec.commandTemplate());
        if (argv.isEmpty()) {
            throw new ConfigException("usb." + spec.id() + ".command is empty");
        }
        boolean hasOutput = false;
        for (String t : argv) {
            Matcher m = PLACEHOLDER.matcher(t);
            while (m.find()) {
                if (!PLACEHOLDERS.contains(m.group(1))) {
                    throw new ConfigException("usb." + spec.id() + ".command uses unknown placeholder {" + m.group(1)
                            + "}; allowed: " + PLACEHOLDERS);
                }
                hasOutput |= m.group(1).equals("output");
            }
        }
        if (!hasOutput) {
            throw new ConfigException("usb." + spec.id() + ".command must contain {output}");
        }
        if (!SAFE_DEVICE.matcher(spec.device()).matches() || spec.device().startsWith("-")) {
            throw new ConfigException("usb." + spec.id() + ".device contains characters that are not allowed");
        }
    }

    /** Splits on whitespace; double quotes group words. No escapes, no expansion: what you write is what is passed. */
    static List<String> tokenize(String template) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuote = false;
        boolean has = false;
        for (char ch : template.toCharArray()) {
            if (ch == '"') {
                inQuote = !inQuote;
                has = true;
            } else if (Character.isWhitespace(ch) && !inQuote) {
                if (has) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    has = false;
                }
            } else {
                cur.append(ch);
                has = true;
            }
        }
        if (has) {
            out.add(cur.toString());
        }
        return out;
    }

    @Override
    public String deviceKey() {
        return spec.type() + ":" + spec.id();
    }

    @Override
    public String label() {
        return spec.label();
    }

    @Override
    public String adapterType() {
        return spec.type();
    }

    @Override
    public String deviceRef() {
        return spec.device();
    }

    @Override
    public Map<String, Object> capabilities() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("resolutions", spec.resolutions());
        m.put("colorModes", spec.colorModes());
        m.put("sources", spec.sources());
        m.put("duplex", spec.duplex());
        return m;
    }

    /** Validated values for the placeholders, or an error message. Package-visible for tests. */
    Map<String, String> validate(ScanSettings s) {
        Map<String, String> v = new LinkedHashMap<>();
        if (!spec.resolutions().contains(s.resolution())) {
            throw new IllegalArgumentException("Resolution " + s.resolution() + " dpi is not offered by this scanner.");
        }
        if (!spec.colorModes().contains(s.colorMode()) || !SAFE_WORD.matcher(s.colorMode()).matches()) {
            throw new IllegalArgumentException("Colour mode is not offered by this scanner.");
        }
        if (!spec.sources().contains(s.source()) || !SAFE_WORD.matcher(s.source()).matches()) {
            throw new IllegalArgumentException("Scan source is not offered by this scanner.");
        }
        if (s.duplex() && !spec.duplex()) {
            throw new IllegalArgumentException("This scanner does not do two-sided scanning.");
        }
        v.put("device", spec.device());
        v.put("resolution", Integer.toString(s.resolution()));
        v.put("colorMode", s.colorMode());
        v.put("source", s.source());
        v.put("duplex", Boolean.toString(s.duplex()));
        return v;
    }

    /** The helper program must exist on this PC; whether the scanner itself answers is found by a test scan. */
    @Override
    public Probe probe() {
        String exe = argv.get(0);
        boolean found;
        if (exe.contains("/") || exe.contains("\\")) {
            found = Files.isExecutable(Path.of(exe));
        } else {
            found = false;
            String path = System.getenv("PATH");
            String[] exts = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win") ? new String[]{"", ".exe", ".cmd", ".bat"} : new String[]{""};
            for (String dir : path == null ? new String[0] : path.split(java.io.File.pathSeparator)) {
                for (String ext : exts) {
                    if (!dir.isBlank() && Files.isExecutable(Path.of(dir, exe + ext))) {
                        found = true;
                    }
                }
            }
        }
        return found ? Probe.verified("The scanning helper \"" + exe + "\" is installed. Run a test scan to confirm the scanner itself.")
                : Probe.failed("DRIVER_MISSING", "The scanning helper \"" + exe + "\" is not installed on the gateway PC, so USB scanner "
                + "\"" + label() + "\" cannot be used. Install its driver or helper there, or send scans through scan-to-folder.");
    }

    /** The argv that would run; one item per template token, values substituted in place. */
    List<String> buildArgv(Map<String, String> values, Path output) {
        List<String> out = new ArrayList<>();
        for (String token : argv) {
            Matcher m = PLACEHOLDER.matcher(token);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                String val = m.group(1).equals("output") ? output.toString() : values.get(m.group(1));
                m.appendReplacement(sb, Matcher.quoteReplacement(val));
            }
            m.appendTail(sb);
            String item = sb.toString();
            if (token.matches("\\{(device|colorMode|source)\\}") && item.startsWith("-")) {
                throw new IllegalArgumentException("A value would be read as an option.");
            }
            out.add(item);
        }
        return out;
    }

    @Override
    public ScanOutcome scan(ScanSettings settings, CancelSignal cancel, LeaseRenewer lease) {
        Map<String, String> values;
        try {
            values = validate(settings);
        } catch (IllegalArgumentException e) {
            return ScanOutcome.failure("UNSUPPORTED_SETTING", e.getMessage());
        }
        Path out = null;
        try {
            Files.createDirectories(scratch);
            boolean dir = spec.outputKind().equals("jpeg-dir");
            String id = UUID.randomUUID().toString();
            out = scratch.resolve("scan-" + id + (dir ? "" : ".pdf"));
            if (dir) {
                Files.createDirectory(out);
            }
            ProcessBuilder pb = new ProcessBuilder(buildArgv(values, out));
            pb.redirectErrorStream(true);
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            Process proc = pb.start();
            proc.getOutputStream().close();
            long deadline = System.nanoTime() + spec.timeout().toNanos();
            while (!proc.waitFor(150, TimeUnit.MILLISECONDS)) {
                if (cancel.isCancelled()) {
                    kill(proc);
                    return ScanOutcome.cancelled();
                }
                if (System.nanoTime() > deadline) {
                    kill(proc);
                    return ScanOutcome.failure("SCAN_TIMEOUT", "The scanner driver took too long and was stopped.");
                }
            }
            if (cancel.isCancelled()) {
                return ScanOutcome.cancelled();
            }
            int code = proc.exitValue();
            if (code != 0) {
                log.warn("Scanner command for {} exited with {}", spec.id(), code);
                return switch (code) {
                    case 10 -> ScanOutcome.failure("FEEDER_EMPTY", "The document feeder is empty. Load the pages and scan again.");
                    case 11 -> ScanOutcome.failure("PAPER_JAM", "Paper is jammed in the scanner. Clear the jam and scan again.");
                    case 12 -> ScanOutcome.failure("DEVICE_BUSY", "The scanner is busy. Try again in a moment.");
                    case 13 -> ScanOutcome.failure("DEVICE_UNREACHABLE", "The scanner cannot be reached. Check the cable and power.");
                    default -> ScanOutcome.failure("SCAN_COMMAND_FAILED", "The scanner driver reported an error (exit code " + code + ").");
                };
            }
            Path pdf = out;
            if (dir) {
                List<Path> jpegs;
                try (Stream<Path> s = Files.list(out)) {
                    jpegs = s.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).matches(".*\\.jpe?g"))
                            .sorted(Comparator.comparing(p -> p.getFileName().toString())).toList();
                }
                if (jpegs.isEmpty()) {
                    return ScanOutcome.failure("NO_PAGES", "The scanner returned no pages. Check that paper is loaded.");
                }
                pdf = scratch.resolve("scan-" + id + ".pdf");
                JpegPdfWriter.write(jpegs, settings.resolution(), pdf);
            }
            if (!PdfFiles.looksComplete(pdf)) {
                Files.deleteIfExists(pdf);
                return ScanOutcome.failure("INCOMPLETE_SCAN", "The scanner driver did not produce a complete PDF. Scan again.");
            }
            Path result = pdf;
            if (!dir) {
                out = null; // the PDF is the result; for jpeg-dir the page directory is cleaned in finally
            }
            return ScanOutcome.success(result);
        } catch (IOException e) {
            return ScanOutcome.failure("SCAN_COMMAND_FAILED", "The scanner driver could not be started. Check the configured command.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ScanOutcome.cancelled();
        } finally {
            if (out != null) {
                deleteQuietly(out);
            }
        }
    }

    private static void kill(Process p) {
        p.destroyForcibly();
        try {
            p.waitFor(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void deleteQuietly(Path p) {
        try {
            if (Files.isDirectory(p)) {
                try (Stream<Path> s = Files.walk(p)) {
                    s.sorted(Comparator.reverseOrder()).forEach(x -> x.toFile().delete());
                }
            } else {
                Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
            // best effort
        }
    }
}
