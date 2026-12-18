package com.oak.dms.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * eSCL (AirScan) over HTTP. Only talks to the one address the administrator configured; a Location header from the device
 * is only ever used for its path, so a misbehaving device cannot send the gateway elsewhere.
 */
public class EsclAdapter implements ScannerAdapter {
    private static final Logger log = LoggerFactory.getLogger(EsclAdapter.class);
    private static final List<Integer> STANDARD_RES = List.of(75, 100, 150, 200, 300, 400, 600, 1200);

    record Caps(List<Integer> resolutions, List<String> colorModes, List<String> sources, boolean duplex, boolean pdf, boolean jpeg,
                int maxWidth, int maxHeight) {
        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("resolutions", resolutions);
            m.put("colorModes", colorModes);
            m.put("sources", sources);
            m.put("duplex", duplex);
            m.put("multiPage", jpeg); // pages come back as images and are joined into one PDF by the gateway
            return m;
        }
    }

    private final String name;
    private final String base;
    private final Path scratch;
    private final boolean preferPdf;
    private final Duration scanTimeout;
    private final Duration pollDelay;
    private final HttpClient http;
    private volatile Caps caps;
    private volatile long capsAt;

    public EsclAdapter(String name, String baseUrl, Path scratchDir, boolean preferPdf, Duration scanTimeout, Duration pollDelay) {
        this.name = name;
        this.base = baseUrl.replaceAll("/+$", "");
        this.scratch = scratchDir;
        this.preferPdf = preferPdf;
        this.scanTimeout = scanTimeout;
        this.pollDelay = pollDelay;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override
    public String deviceKey() {
        URI u = URI.create(base);
        return "escl:" + u.getHost() + ":" + (u.getPort() < 0 ? ("https".equals(u.getScheme()) ? 443 : 80) : u.getPort());
    }

    @Override
    public String label() {
        return name;
    }

    @Override
    public String adapterType() {
        return "escl";
    }

    @Override
    public String deviceRef() {
        return base;
    }

    @Override
    public Map<String, Object> capabilities() {
        try {
            return capabilitiesOrThrow().toMap();
        } catch (IOException e) {
            return caps != null ? caps.toMap() : Map.of();
        }
    }

    /**
     * A fresh read of /ScannerCapabilities, told apart: nothing answered (unreachable), something answered that is not an
     * eSCL scanner (incompatible), or a scanner that offers no output format we can use (incompatible).
     */
    @Override
    public Probe probe() {
        try {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + "/ScannerCapabilities")).timeout(Duration.ofSeconds(8))
                    .GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (r.statusCode() != 200) {
                return Probe.failed("PROTOCOL_INCOMPATIBLE", "A device answered at this address, but not as an eSCL (AirScan) scanner (HTTP "
                        + r.statusCode() + "). If it is a printer or an older scanner, use scan-to-folder instead.");
            }
            Caps c;
            try {
                c = parseCapabilities(r.body());
            } catch (Exception e) {
                return Probe.failed("PROTOCOL_INCOMPATIBLE", "The device answered, but not with eSCL scanner capabilities.");
            }
            if (!c.pdf() && !c.jpeg()) {
                return Probe.failed("PROTOCOL_INCOMPATIBLE", "The scanner offers neither PDF nor JPEG output over eSCL.");
            }
            caps = c;
            capsAt = System.currentTimeMillis();
            return Probe.verified("Connected to an eSCL scanner (" + (c.pdf() ? "PDF" : "JPEG") + " output).");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Probe.failed("SCANNER_UNREACHABLE", "The check was interrupted.");
        } catch (IOException e) {
            return Probe.failed("SCANNER_UNREACHABLE", "Nothing answered at " + base + ". Check the scanner is on, on the same network "
                    + "as the gateway, and that the address is right.");
        }
    }

    private Caps capabilitiesOrThrow() throws IOException {
        if (caps != null && System.currentTimeMillis() - capsAt < 60_000) {
            return caps;
        }
        try {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + "/ScannerCapabilities")).timeout(Duration.ofSeconds(8))
                    .GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (r.statusCode() != 200) {
                throw new IOException("ScannerCapabilities HTTP " + r.statusCode());
            }
            caps = parseCapabilities(r.body());
            capsAt = System.currentTimeMillis();
            return caps;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Unreadable ScannerCapabilities: " + e.getClass().getSimpleName());
        }
    }

    // ---- scan -----------------------------------------------------------------------------------------------------

    @Override
    public ScanOutcome scan(ScanSettings s, CancelSignal cancel, LeaseRenewer lease) {
        return scanInternal(s, cancel, lease, false);
    }

    @Override
    public boolean supportsMultiPage() {
        try {
            return capabilitiesOrThrow().jpeg();
        } catch (IOException e) {
            return caps != null && caps.jpeg();
        }
    }

    @Override
    public ScanOutcome scanPages(ScanSettings s, CancelSignal cancel, LeaseRenewer lease) {
        return scanInternal(s, cancel, lease, true);
    }

    /** @param pagesOnly one pass of a multi-page job: always JPEG, and the page files are returned instead of a PDF */
    private ScanOutcome scanInternal(ScanSettings s, CancelSignal cancel, LeaseRenewer lease, boolean pagesOnly) {
        Caps c;
        try {
            c = capabilitiesOrThrow();
        } catch (IOException e) {
            return unreachable();
        }
        String invalid = validate(s, c);
        if (invalid != null) {
            return ScanOutcome.failure("UNSUPPORTED_SETTING", invalid);
        }
        boolean usePdf = !pagesOnly && c.pdf() && (preferPdf || !c.jpeg());
        if (!usePdf && !c.jpeg()) {
            return ScanOutcome.failure("UNSUPPORTED_FORMAT", "The scanner offers neither PDF nor JPEG output.");
        }
        String jobUrl = null;
        List<Path> pages = new ArrayList<>();
        Path out = null;
        try {
            Files.createDirectories(scratch);
            HttpResponse<String> post = http.send(HttpRequest.newBuilder(URI.create(base + "/ScanJobs")).timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "text/xml")
                    .POST(HttpRequest.BodyPublishers.ofString(settingsXml(s, c, usePdf ? "application/pdf" : "image/jpeg"))).build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (post.statusCode() != 201) {
                ScanOutcome f = classify(post.statusCode(), 0);
                return f != null ? f : ScanOutcome.failure("DEVICE_ERROR", "The scanner refused the scan (HTTP " + post.statusCode() + ").");
            }
            String loc = post.headers().firstValue("Location").orElse(null);
            if (loc == null) {
                return ScanOutcome.failure("DEVICE_ERROR", "The scanner did not say where the scan job is.");
            }
            jobUrl = jobUrl(loc);
            long deadline = System.nanoTime() + scanTimeout.toNanos();
            while (true) {
                if (cancel.isCancelled()) {
                    return ScanOutcome.cancelled();
                }
                if (System.nanoTime() > deadline) {
                    return ScanOutcome.failure("SCAN_TIMEOUT", "The scan took too long and was stopped.");
                }
                Path tmp = Files.createTempFile(scratch, "page-", ".part");
                HttpResponse<Path> r = getCancellable(jobUrl + "/NextDocument", tmp, cancel);
                if (r == null) {
                    Files.deleteIfExists(tmp);
                    return ScanOutcome.cancelled();
                }
                int code = r.statusCode();
                if (code == 200) {
                    pages.add(tmp);
                    lease.renew();
                    continue;
                }
                Files.deleteIfExists(tmp);
                if (code == 404) {
                    String reason = statusReason();
                    if (reason != null && (reason.equals("PAPER_JAM") || reason.equals("COVER_OPEN") || (reason.equals("FEEDER_EMPTY") && pages.isEmpty()))) {
                        return failure(reason);
                    }
                    break;
                }
                if (code == 503) {
                    String reason = statusReason();
                    if (reason != null) {
                        return failure(reason);
                    }
                    sleep(pollDelay, cancel);
                    continue;
                }
                return ScanOutcome.failure("DEVICE_ERROR", "The scanner stopped the scan (HTTP " + code + "). No pages were kept.");
            }
            if (pages.isEmpty()) {
                return ScanOutcome.failure("NO_PAGES", "The scanner returned no pages. Check that paper is loaded.");
            }
            if (pagesOnly) {
                for (Path p : pages) {
                    if (!isJpeg(p)) {
                        return ScanOutcome.failure("UNSUPPORTED_FORMAT", "The scanner returned a page in a format the gateway cannot use.");
                    }
                }
                List<Path> kept = new ArrayList<>(pages);
                pages.clear(); // handed to the caller: the cleanup below must not delete them
                return ScanOutcome.pages(kept);
            }
            out = Files.createTempFile(scratch, "scan-", ".pdf");
            ScanOutcome assembled = assemble(pages, s.resolution(), out);
            if (!assembled.isSuccess()) {
                Files.deleteIfExists(out);
                return assembled;
            }
            Path result = out;
            out = null;
            return ScanOutcome.success(result);
        } catch (java.net.http.HttpTimeoutException | java.net.ConnectException e) {
            return unreachable();
        } catch (IOException e) {
            log.warn("eSCL scan failed on {}: {}", name, e.getClass().getSimpleName());
            return unreachable();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ScanOutcome.cancelled();
        } finally {
            for (Path p : pages) {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best effort
                }
            }
            if (out != null) {
                try {
                    Files.deleteIfExists(out);
                } catch (IOException ignored) {
                    // best effort
                }
            }
            if (jobUrl != null) {
                deleteJob(jobUrl);
            }
        }
    }

    private static ScanOutcome unreachable() {
        return ScanOutcome.failure("DEVICE_UNREACHABLE", "The scanner cannot be reached. Check that it is switched on and on the network.");
    }

    private static ScanOutcome failure(String code) {
        return ScanOutcome.failure(code, switch (code) {
            case "PAPER_JAM" -> "Paper is jammed in the scanner. Clear the jam and scan again; no pages were saved.";
            case "FEEDER_EMPTY" -> "The document feeder is empty. Load the pages and scan again.";
            case "COVER_OPEN" -> "The scanner cover or feeder door is open. Close it and scan again.";
            case "DEVICE_BUSY" -> "The scanner is busy. Try again in a moment.";
            default -> "The scanner reported a problem.";
        });
    }

    /** What a refusal at job creation means: busy, or something the status page explains. */
    private ScanOutcome classify(int httpStatus, int pages) {
        if (httpStatus == 503 || httpStatus == 409) {
            String reason = statusReason();
            return failure(reason != null ? reason : "DEVICE_BUSY");
        }
        return null;
    }

    private static boolean isJpeg(Path p) throws IOException {
        try (var in = Files.newInputStream(p)) {
            byte[] head = in.readNBytes(3);
            return head.length >= 3 && (head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8;
        }
    }

    private ScanOutcome assemble(List<Path> pages, int dpi, Path out) throws IOException {
        List<Path> jpegs = new ArrayList<>();
        List<Path> pdfs = new ArrayList<>();
        for (Path p : pages) {
            byte[] head = new byte[5];
            try (var in = Files.newInputStream(p)) {
                int n = in.readNBytes(head, 0, 5);
                if (n >= 3 && (head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8) {
                    jpegs.add(p);
                } else if (n == 5 && new String(head, StandardCharsets.ISO_8859_1).equals("%PDF-")) {
                    pdfs.add(p);
                } else {
                    return ScanOutcome.failure("UNSUPPORTED_FORMAT", "The scanner returned a page in a format the gateway cannot use.");
                }
            }
        }
        if (!pdfs.isEmpty() && !jpegs.isEmpty()) {
            return ScanOutcome.failure("UNSUPPORTED_FORMAT", "The scanner mixed PDF and image pages.");
        }
        if (!pdfs.isEmpty()) {
            if (pdfs.size() > 1) {
                return ScanOutcome.failure("MULTI_PDF_UNSUPPORTED", "The scanner returned several separate PDFs. Set escl.prefer.pdf=false "
                        + "so pages are collected as images and assembled into one PDF.");
            }
            if (!PdfFiles.looksComplete(pdfs.get(0))) {
                return ScanOutcome.failure("INCOMPLETE_SCAN", "The scanner returned an incomplete PDF. Scan again.");
            }
            Files.copy(pdfs.get(0), out, StandardCopyOption.REPLACE_EXISTING);
            return ScanOutcome.success(out);
        }
        try {
            JpegPdfWriter.write(jpegs, dpi, out);
        } catch (IOException e) {
            return ScanOutcome.failure("UNSUPPORTED_FORMAT", "The scanned pages could not be assembled into a PDF.");
        }
        return ScanOutcome.success(out);
    }

    // ---- HTTP helpers ------------------------------------------------------------------------------------------------

    private String jobUrl(String location) {
        URI b = URI.create(base);
        String origin = b.getScheme() + "://" + b.getRawAuthority();
        URI loc = URI.create(location);
        String path = loc.getRawPath();
        if (loc.isAbsolute() || (path != null && path.startsWith("/"))) {
            return origin + path;
        }
        return base + "/" + location;
    }

    private HttpResponse<Path> getCancellable(String url, Path target, CancelSignal cancel) throws IOException, InterruptedException {
        CompletableFuture<HttpResponse<Path>> f = http.sendAsync(HttpRequest.newBuilder(URI.create(url)).timeout(scanTimeout).GET().build(),
                HttpResponse.BodyHandlers.ofFile(target));
        while (true) {
            if (cancel.isCancelled()) {
                f.cancel(true);
                return null;
            }
            try {
                return f.get(200, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                // keep waiting, re-check cancel
            } catch (ExecutionException e) {
                Throwable t = e.getCause();
                if (t instanceof IOException io) {
                    throw io;
                }
                throw new IOException(t == null ? "failed" : t.getClass().getSimpleName());
            }
        }
    }

    private void deleteJob(String jobUrl) {
        try {
            http.send(HttpRequest.newBuilder(URI.create(jobUrl)).timeout(Duration.ofSeconds(5)).DELETE().build(),
                    HttpResponse.BodyHandlers.discarding());
        } catch (IOException e) {
            // best effort
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Reads ScannerStatus and returns PAPER_JAM, FEEDER_EMPTY, COVER_OPEN, DEVICE_ERROR or null if nothing is wrong. */
    String statusReason() {
        try {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + "/ScannerStatus")).timeout(Duration.ofSeconds(5)).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (r.statusCode() != 200) {
                return null;
            }
            Document d = parseXml(r.body());
            StringBuilder sb = new StringBuilder();
            for (String tag : List.of("AdfState", "StateReason", "StateReasons", "JobStateReason", "JobStateReasons", "State")) {
                for (Element e : all(d.getDocumentElement(), tag)) {
                    sb.append(' ').append(e.getTextContent().toLowerCase(Locale.ROOT));
                }
            }
            String t = sb.toString();
            if (t.contains("jam") || t.contains("mispick")) {
                return "PAPER_JAM";
            }
            if (t.contains("empty") || t.contains("nopaper") || t.contains("no-paper")) {
                return "FEEDER_EMPTY";
            }
            if (t.contains("door") || t.contains("hatch") || t.contains("cover")) {
                return "COVER_OPEN";
            }
            if (t.contains("stopped") || t.contains("down")) {
                return "DEVICE_ERROR";
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private static void sleep(Duration d, CancelSignal cancel) throws InterruptedException {
        long end = System.nanoTime() + d.toNanos();
        while (System.nanoTime() < end && !cancel.isCancelled()) {
            Thread.sleep(Math.min(50, Math.max(1, d.toMillis())));
        }
    }

    // ---- XML --------------------------------------------------------------------------------------------------------------

    private static String validate(ScanSettings s, Caps c) {
        if (!c.resolutions().isEmpty() && !c.resolutions().contains(s.resolution())) {
            return "Resolution " + s.resolution() + " dpi is not supported by this scanner.";
        }
        if (!c.colorModes().isEmpty() && !c.colorModes().contains(s.colorMode())) {
            return "Colour mode " + s.colorMode() + " is not supported by this scanner.";
        }
        if (!c.sources().isEmpty() && !c.sources().contains(s.source())) {
            return "Source " + s.source() + " is not supported by this scanner.";
        }
        if (s.duplex() && !(c.duplex() && "feeder".equals(s.source()))) {
            return "Two-sided scanning needs the document feeder with duplex support.";
        }
        return null;
    }

    static String settingsXml(ScanSettings s, Caps c, String mime) {
        String color = switch (s.colorMode()) {
            case "gray" -> "Grayscale8";
            case "bw" -> "BlackAndWhite1";
            default -> "RGB24";
        };
        int w = c.maxWidth() > 0 ? c.maxWidth() : 2550;
        int h = c.maxHeight() > 0 ? c.maxHeight() : 3507;
        boolean feeder = "feeder".equals(s.source());
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<scan:ScanSettings xmlns:pwg=\"http://www.pwg.org/schemas/2010/12/sm\" xmlns:scan=\"http://schemas.hp.com/imaging/escl/2011/05/03\">"
                + "<pwg:Version>2.0</pwg:Version>"
                + "<pwg:ScanRegions><pwg:ScanRegion><pwg:ContentRegionUnits>escl:ThreeHundredthsOfInches</pwg:ContentRegionUnits>"
                + "<pwg:XOffset>0</pwg:XOffset><pwg:YOffset>0</pwg:YOffset><pwg:Width>" + w + "</pwg:Width><pwg:Height>" + h + "</pwg:Height>"
                + "</pwg:ScanRegion></pwg:ScanRegions>"
                + "<pwg:InputSource>" + (feeder ? "Feeder" : "Platen") + "</pwg:InputSource>"
                + "<pwg:DocumentFormat>" + mime + "</pwg:DocumentFormat>"
                + "<scan:ColorMode>" + color + "</scan:ColorMode>"
                + "<scan:XResolution>" + s.resolution() + "</scan:XResolution><scan:YResolution>" + s.resolution() + "</scan:YResolution>"
                + (feeder ? "<scan:Duplex>" + s.duplex() + "</scan:Duplex>" : "")
                + "</scan:ScanSettings>";
    }

    static Caps parseCapabilities(String xml) throws Exception {
        Element root = parseXml(xml).getDocumentElement();
        TreeSet<Integer> res = new TreeSet<>();
        for (Element d : all(root, "DiscreteResolution")) {
            Integer x = intChild(d, "XResolution");
            if (x != null) {
                res.add(x);
            }
        }
        for (Element rr : all(root, "ResolutionRange")) {
            for (Element xr : all(rr, "XResolution")) {
                Integer min = intChild(xr, "Min");
                Integer max = intChild(xr, "Max");
                if (min != null && max != null) {
                    STANDARD_RES.stream().filter(v -> v >= min && v <= max).forEach(res::add);
                }
            }
        }
        List<String> colors = new ArrayList<>();
        for (Element cm : all(root, "ColorMode")) {
            String mapped = switch (cm.getTextContent().trim()) {
                case "RGB24", "RGB48" -> "color";
                case "Grayscale8", "Grayscale16" -> "gray";
                case "BlackAndWhite1" -> "bw";
                default -> null;
            };
            if (mapped != null && !colors.contains(mapped)) {
                colors.add(mapped);
            }
        }
        List<String> sources = new ArrayList<>();
        if (!all(root, "Platen").isEmpty()) {
            sources.add("platen");
        }
        if (!all(root, "Adf").isEmpty()) {
            sources.add("feeder");
        }
        boolean duplex = !all(root, "AdfDuplexInputCaps").isEmpty();
        boolean pdf = false;
        boolean jpeg = false;
        for (String tag : List.of("DocumentFormat", "DocumentFormatExt")) {
            for (Element e : all(root, tag)) {
                String t = e.getTextContent().trim().toLowerCase(Locale.ROOT);
                pdf |= t.equals("application/pdf");
                jpeg |= t.equals("image/jpeg");
            }
        }
        int mw = 0;
        int mh = 0;
        for (Element e : all(root, "MaxWidth")) {
            mw = Math.max(mw, parseInt(e.getTextContent()));
        }
        for (Element e : all(root, "MaxHeight")) {
            mh = Math.max(mh, parseInt(e.getTextContent()));
        }
        return new Caps(List.copyOf(res), colors, sources, duplex, pdf, jpeg, mw, mh);
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static Integer intChild(Element parent, String local) {
        for (Element e : all(parent, local)) {
            int v = parseInt(e.getTextContent());
            if (v > 0) {
                return v;
            }
        }
        return null;
    }

    private static Document parseXml(String xml) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        f.setXIncludeAware(false);
        f.setExpandEntityReferences(false);
        return f.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
    }

    private static List<Element> all(Node from, String localName) {
        List<Element> out = new ArrayList<>();
        collect(from, localName, out);
        return out;
    }

    private static void collect(Node n, String localName, List<Element> out) {
        for (Node c = n.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (c instanceof Element e) {
                String ln = e.getLocalName() != null ? e.getLocalName() : e.getNodeName();
                if (ln.equals(localName)) {
                    out.add(e);
                }
                collect(e, localName, out);
            }
        }
    }
}
