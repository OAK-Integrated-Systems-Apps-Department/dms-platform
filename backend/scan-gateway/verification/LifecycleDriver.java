package com.oak.dms.gateway;

import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/**
 * Drives the REAL packaged Windows gateway (DMS-Gateway.exe with its bundled runtime) through install, pairing, startup
 * registration, reconnection, a connection check, a scan, an upgrade, removal and reinstall - against a local fake DMS and
 * a fake eSCL scanner. Run by hand; it is not part of the repository.
 *
 * args: work-dir v1-app-image v2-app-image
 */
public class LifecycleDriver {
    static final String TASK = "DMS Scan Gateway";
    static final String RUN = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run";
    static final List<String> results = new ArrayList<>();
    static final List<Process> started = new ArrayList<>();
    static Path work, local, data, install;
    static FakeDms dms;
    static FakeEscl escl;
    static Map<String, String> env;
    static final AtomicInteger pairCalls = new AtomicInteger();
    static final java.util.Set<String> goodCodes = java.util.concurrent.ConcurrentHashMap.newKeySet();

    static void result(String name, boolean ok, String detail) {
        String line = (ok ? "PASS " : "FAIL ") + name + (detail == null || detail.isEmpty() ? "" : "  -- " + detail);
        results.add(line);
        System.out.println(line);
    }

    static boolean await(String what, int seconds, BooleanSupplier c) throws InterruptedException {
        long end = System.currentTimeMillis() + seconds * 1000L;
        while (System.currentTimeMillis() < end) {
            if (c.getAsBoolean()) return true;
            Thread.sleep(200);
        }
        return false;
    }

    static Process start(Path exe, String... args) throws IOException {
        List<String> cmd = new ArrayList<>();
        cmd.add(exe.toString());
        cmd.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        pb.environment().putAll(env);
        // a PC with no Java: no JAVA_HOME, and no PATH entry that could lead to one
        pb.environment().keySet().removeIf(k -> k.equalsIgnoreCase("JAVA_HOME") || k.equalsIgnoreCase("JDK_HOME") || k.equalsIgnoreCase("JRE_HOME")
                || k.equalsIgnoreCase("JAVA_TOOL_OPTIONS") || k.equalsIgnoreCase("_JAVA_OPTIONS"));
        pb.environment().keySet().stream().filter(k -> k.equalsIgnoreCase("PATH")).findFirst().ifPresent(k -> {
            String clean = java.util.Arrays.stream(pb.environment().get(k).split(java.io.File.pathSeparator))
                    .filter(d -> !Files.exists(Path.of(d.isBlank() ? "." : d).resolve("java.exe"))).collect(java.util.stream.Collectors.joining(java.io.File.pathSeparator));
            pb.environment().put(k, clean);
        });
        Process p = pb.start();
        started.add(p);
        return p;
    }

    static void kill(Process p) throws InterruptedException {
        if (p == null) return;
        p.descendants().forEach(ProcessHandle::destroyForcibly);
        p.destroyForcibly();
        p.waitFor(15, TimeUnit.SECONDS);
        Thread.sleep(500);
    }

    static String run(List<String> cmd, int[] exit) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        p.waitFor(60, TimeUnit.SECONDS);
        exit[0] = p.exitValue();
        return out;
    }

    static String sha(Path f) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(f)));
    }

    static boolean MSI;
    static String msiexec(Path msi, boolean remove, String name) throws Exception {
        Path log = work.resolve(name + ".log");
        Process p = new ProcessBuilder("msiexec", remove ? "/x" : "/i", msi.toString(), "/qn", "/l*v", log.toString()).start();
        p.getInputStream().readAllBytes();
        boolean done = p.waitFor(300, TimeUnit.SECONDS);
        return done ? String.valueOf(p.exitValue()) : "hung";
    }
    static List<Path> shortcuts() throws IOException {
        List<Path> r = new java.util.ArrayList<>();
        Path sm = Path.of(System.getenv("APPDATA"), "Microsoft", "Windows", "Start Menu", "Programs", "DMS", "DMS-Gateway.lnk");
        Path dt = Path.of(System.getProperty("user.home"), "Desktop", "DMS-Gateway.lnk");
        if (Files.exists(sm)) r.add(sm);
        if (Files.exists(dt)) r.add(dt);
        return r;
    }
    static int arpEntries() throws Exception {
        int n = 0;
        for (String root : new String[]{"HKCU", "HKLM"}) { // Windows records a per-user MSI's Apps entry in either place
            String o = run(List.of("reg", "query", root + "\\Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall", "/s", "/f", "DMS-Gateway", "/d"), new int[1]);
            n += (int) o.lines().filter(l -> l.contains("DisplayName") && l.contains("DMS-Gateway")).count();
        }
        return n;
    }

    static void copyTree(Path from, Path to) throws IOException {
        try (var s = Files.walk(from)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                Path t = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(t);
                else Files.copy(p, t, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    static void deleteTree(Path dir) throws IOException, InterruptedException {
        for (int attempt = 1; ; attempt++) { // a just-killed program (or a virus scanner) can hold a file for a moment
            try {
                if (!Files.exists(dir)) return;
                try (var s = Files.walk(dir)) {
                    for (Path p : (Iterable<Path>) s.sorted(java.util.Comparator.reverseOrder())::iterator) { p.toFile().setWritable(true); Files.delete(p); }
                }
                return;
            } catch (IOException e) {
                if (attempt >= 15) throw e;
                Thread.sleep(1000);
            }
        }
    }

    static boolean heartbeatSince(int from) {
        return dms.heartbeats.size() > from;
    }

    static String lanIp() throws Exception {
        try (DatagramSocket s = new DatagramSocket()) {
            s.connect(InetAddress.getByName("10.255.255.255"), 1);
            return s.getLocalAddress().getHostAddress();
        }
    }

    /** Forwards LAN-side connections to the loopback-only fake scanner so it looks like an office-network device. */
    static ServerSocket forward(int toPort) throws IOException {
        ServerSocket ss = new ServerSocket(0, 50, InetAddress.getByName("0.0.0.0"));
        Thread t = new Thread(() -> {
            while (!ss.isClosed()) {
                try {
                    Socket in = ss.accept();
                    Socket out = new Socket(InetAddress.getLoopbackAddress(), toPort);
                    pipe(in, out);
                    pipe(out, in);
                } catch (IOException e) {
                    return;
                }
            }
        }, "forwarder");
        t.setDaemon(true);
        t.start();
        return ss;
    }

    static void pipe(Socket a, Socket b) {
        Thread t = new Thread(() -> {
            try (a; b) {
                a.getInputStream().transferTo(b.getOutputStream());
            } catch (IOException ignored) {
            }
        });
        t.setDaemon(true);
        t.start();
    }

    static void pairEndpoint() {
        dms.server.createContext("/api/v1/scan-gateway/pair", (HttpExchange ex) -> {
            pairCalls.incrementAndGet();
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String code = FakeDms.JSON.readTree(body.isBlank() ? "{}" : body).path("code").asText();
            byte[] out;
            int status;
            if (goodCodes.remove(code)) {
                status = 200;
                out = FakeDms.JSON.writeValueAsBytes(Map.of("gatewayId", UUID.randomUUID().toString(), "label", "Lifecycle gateway", "key", dms.key));
            } else {
                status = 400;
                out = "{\"code\":\"PAIRING_CODE_INVALID\"}".getBytes(StandardCharsets.UTF_8);
            }
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
    }

    static boolean taskExists() throws Exception {
        int[] e = new int[1];
        run(List.of("reg", "query", RUN, "/v", TASK), e);
        return e[0] == 0;
    }

    public static void main(String[] a) throws Exception {
        work = Path.of(a[0]);
        Path v1 = Path.of(a[1]);
        Path v2 = Path.of(a[2]);
        deleteTree(work.resolve("run"));
        Path run = work.resolve("run");
        local = run.resolve("localappdata");
        data = local.resolve("DMS-Gateway-Data");
        MSI = a.length > 3 && a[3].equals("msi");
        install = MSI ? Path.of(System.getenv("LOCALAPPDATA"), "DMS-Gateway") : run.resolve("installed").resolve("DMS-Gateway");
        Files.createDirectories(local);
        env = Map.of("LOCALAPPDATA", local.toString());
        Path props = data.resolve("gateway.properties");
        Path exe = install.resolve("DMS-Gateway.exe");

        dms = new FakeDms();
        escl = new FakeEscl();
        pairEndpoint();
        ServerSocket fwd = forward(escl.server.getAddress().getPort());
        String lan = lanIp();
        Process gw = null;
        boolean taskBefore = taskExists();
        try {
            if (MSI && (Files.exists(install) || arpEntries() > 0)) {
                System.out.println("ABORT: DMS-Gateway is already installed on this PC; not touching it.");
                return;
            }
            if (taskBefore) {
                System.out.println("ABORT: a sign-in entry named '" + TASK + "' already exists on this PC; not touching it.");
                return;
            }
            // ---- fresh install (a copy of the packaged app-image) -------------------------------------------------
            if (MSI) {
                String code = msiexec(v1, false, "msi-install-1");
                result("MSI install (no administrator): exit code 0", "0".equals(code), "exit " + code);
                result("MSI install: Start menu and desktop shortcuts created, one Apps entry", shortcuts().size() == 2 && arpEntries() == 1, shortcuts() + " arp=" + arpEntries());
            } else copyTree(v1, install);
            result("install: files present (exe, bundled runtime, app jar)", Files.exists(exe) && Files.exists(install.resolve("runtime/bin/server/jvm.dll"))
                    && Files.exists(install.resolve("app/scan-gateway.jar")), install.toString());
            {
                ProcessBuilder probe = new ProcessBuilder("cmd", "/c", "where java");
                probe.environment().keySet().removeIf(k -> k.equalsIgnoreCase("JAVA_HOME"));
                String pk = probe.environment().keySet().stream().filter(k -> k.equalsIgnoreCase("PATH")).findFirst().orElse("PATH");
                probe.environment().put(pk, java.util.Arrays.stream(probe.environment().get(pk).split(java.io.File.pathSeparator))
                        .filter(d -> !Files.exists(Path.of(d.isBlank() ? "." : d).resolve("java.exe"))).collect(java.util.stream.Collectors.joining(java.io.File.pathSeparator)));
                Process pr = probe.start();
                pr.getInputStream().readAllBytes();
                pr.waitFor(30, TimeUnit.SECONDS);
                result("environment: the test PC looks like one with NO Java (JAVA_HOME removed, no java on PATH)", pr.exitValue() != 0, "where java exit=" + pr.exitValue());
            }
            result("pairing data lives OUTSIDE the install folder", !data.startsWith(install) && !install.startsWith(data), data + "  vs  " + install);

            // ---- wrong code is refused ---------------------------------------------------------------------------
            Process bad = start(exe, "--pair", "WRONG999", "--url", dms.url);
            boolean exited = bad.waitFor(60, TimeUnit.SECONDS);
            result("pairing: a wrong code is refused (exit 2) and nothing is saved", exited && bad.exitValue() == 2 && !Files.exists(props),
                    exited ? "exit " + bad.exitValue() : "did not exit");

            // ---- headless pairing + autostart, then it keeps running as the gateway -----------------------------
            goodCodes.add("GOOD1234");
            int hb0 = dms.heartbeats.size();
            gw = start(exe, "--pair", "GOOD1234", "--url", dms.url, "--autostart");
            result("pairing: a good code saves the key", await("props", 60, () -> Files.exists(props)), props.toString());
            result("connect: gateway reaches the DMS and heartbeats (running from the installed exe)", await("hb", 60, () -> heartbeatSince(hb0)), "heartbeats=" + dms.heartbeats.size());
            var hb = dms.heartbeats.isEmpty() ? null : dms.heartbeats.get(dms.heartbeats.size() - 1);
            result("version/OS reported on heartbeat", hb != null && "0.0.1".equals(hb.path("version").asText()) && hb.path("os").asText().toLowerCase().contains("windows"),
                    hb == null ? "no heartbeat" : "version=" + hb.path("version").asText() + " os=" + hb.path("os").asText());
            String text = Files.readString(props);
            result("pairing: key stored, never in the install folder", text.contains("dms.gateway.key=" + dms.key), "key line present in data folder");
            int[] e = new int[1];
            String acl = run(List.of("icacls", props.toString()), e);
            boolean open = acl.toLowerCase().contains("users:") || acl.toLowerCase().contains("everyone") || acl.toLowerCase().contains("authenticated users");
            result("pairing: key file is owner-only (no Users/Everyone ACE)", e[0] == 0 && !open, acl.replace("\r", "").replace("\n", " | ").trim());

            Thread.sleep(1500);
            Files.copy(data.resolve("gateway.log"), run.resolve("first-pairing.log"), StandardCopyOption.REPLACE_EXISTING);
            // ---- automatic startup --------------------------------------------------------------------------------
            boolean task = await("task", 20, () -> {
                try { return taskExists(); } catch (Exception ex) { return false; }
            });
            String xml = task ? run(List.of("reg", "query", RUN, "/v", TASK), e) : "";
            result("autostart: per-user sign-in entry (HKCU Run, no admin) registered and points at the installed exe", task && xml.contains(exe.toString()),
                    task ? xml.replace("\r", "").replace("\n", " ").trim() : "no entry");

            // ---- connection test through the DMS ---------------------------------------------------------------
            String checkId = dms.askCheck("connection", "escl:" + lan + ":" + fwd.getLocalPort(), "http://" + lan + ":" + fwd.getLocalPort() + "/eSCL", "escl");
            boolean answered = await("check", 60, () -> dms.checkResults.containsKey(checkId));
            result("connection test: gateway probes the scanner on the office address and reports it verified", answered && "passed".equals(dms.checkResults.get(checkId).path("state").asText()),
                    answered ? dms.checkResults.get(checkId).toString() : "no answer");

            // ---- scanning: needs the scanner listed in the gateway's own settings -------------------------------------
            kill(gw);
            Files.writeString(props, text + "\nescl.scanners=Front desk|" + escl.url + "\nheartbeat.interval.seconds=2\npoll.interval.seconds=0.5\n", StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING);
            String devKey = "escl:127.0.0.1:" + escl.server.getAddress().getPort();
            int hb1 = dms.heartbeats.size();
            gw = start(exe);
            result("reconnect: restart (no args) reuses the saved pairing, no new pairing call", await("hb", 60, () -> heartbeatSince(hb1)) && pairCalls.get() == 2,
                    "pair calls so far=" + pairCalls.get() + " (1 refused + 1 accepted)");
            var last = dms.heartbeats.get(dms.heartbeats.size() - 1);
            boolean scannerListed = false;
            for (var s : last.path("scanners")) scannerListed |= devKey.equals(s.path("deviceKey").asText());
            result("scanner discovery: configured scanner is announced in the heartbeat", scannerListed, last.path("scanners").toString());
            var job = dms.enqueue(devKey, Map.of("resolution", 300, "colorMode", "color", "source", "platen", "duplex", false));
            boolean doc = await("doc", 90, () -> dms.documents.size() == 1);
            boolean pdf = doc && new String(dms.documents.get(0).bytes(), StandardCharsets.ISO_8859_1).startsWith("%PDF");
            await("completed", 30, () -> "completed".equals(job.status));
            result("scan: a scan job from the DMS produces a PDF uploaded back", pdf && "completed".equals(job.status), doc ? "pdf bytes=" + dms.documents.get(0).bytes().length + " status=" + job.status : "no document, status=" + job.status);

            // ---- upgrade: replace the program, keep the data ------------------------------------------------------
            String before = sha(props);
            if (MSI) {
                final Process running = gw; // left RUNNING on purpose: the installer must stop it itself
                String code = msiexec(v2, false, "msi-upgrade");
                result("MSI upgrade: the installer stopped the running gateway (no locked files)", !running.isAlive(), "");
                result("MSI upgrade: the start-at-sign-in entry survived the upgrade", taskExists(), "");
                result("MSI upgrade 0.0.1 -> 0.0.2 over the old one: exit code 0, still ONE Apps entry, shortcuts kept", "0".equals(code) && arpEntries() == 1 && shortcuts().size() == 2, "exit " + code + " arp=" + arpEntries());
            } else {
                kill(gw);
                deleteTree(install);
                copyTree(v2, install);
            }
            int hb2 = dms.heartbeats.size();
            gw = start(exe);
            boolean up = await("hb", 60, () -> heartbeatSince(hb2));
            var hb2n = dms.heartbeats.get(dms.heartbeats.size() - 1);
            result("upgrade 0.0.1 -> 0.0.2: still paired (no new code), reports the new version", up && pairCalls.get() == 2 && "0.0.2".equals(hb2n.path("version").asText()),
                    "version=" + hb2n.path("version").asText() + ", pair calls=" + pairCalls.get());
            result("upgrade: pairing file byte-identical", before.equals(sha(props)), "");

            // ---- uninstall: remove startup entry, then the program; pairing stays -----------------------------------
            if (MSI) {
                final Process running = gw; // running while the uninstall starts
                String code = msiexec(v2, true, "msi-uninstall");
                result("MSI uninstall: the installer stopped the running gateway", !running.isAlive(), "");
                result("MSI uninstall: exit code 0", "0".equals(code), "exit " + code);
                result("MSI uninstall: the sign-in startup entry is removed BY THE UNINSTALL (no manual step)", !taskExists(), taskExists() ? "entry still present" : "");
                result("MSI uninstall: shortcuts and Apps entry removed", shortcuts().isEmpty() && arpEntries() == 0, shortcuts() + " arp=" + arpEntries());
            } else {
                kill(gw);
                Process rm = start(exe, "--remove-autostart");
                boolean rmDone = rm.waitFor(60, TimeUnit.SECONDS);
                result("uninstall: --remove-autostart exits 0 and the sign-in entry is gone", rmDone && rm.exitValue() == 0 && !taskExists(), rmDone ? "exit " + rm.exitValue() : "hung");
                deleteTree(install);
            }
            result("uninstall: program folder removed; pairing data kept", !Files.exists(exe) && Files.exists(props) && before.equals(sha(props)), "");

            // ---- reinstall: previous pairing is found again ---------------------------------------------------------
            if (MSI) {
                String code = msiexec(v2, false, "msi-reinstall");
                result("MSI reinstall: exit code 0", "0".equals(code), "exit " + code);
            } else copyTree(v2, install);
            int hb3 = dms.heartbeats.size();
            gw = start(exe);
            result("reinstall: reconnects with the preserved pairing, no code needed", await("hb", 60, () -> heartbeatSince(hb3)) && pairCalls.get() == 2, "pair calls=" + pairCalls.get());
            kill(gw);

            // ---- forget the pairing, then pair afresh ------------------------------------------------------------------
            deleteTree(data);
            goodCodes.add("GOOD5678");
            int hb4 = dms.heartbeats.size();
            gw = start(exe, "--pair", "GOOD5678", "--url", dms.url);
            result("re-pair after forgetting: a new code works", await("hb", 60, () -> heartbeatSince(hb4)) && pairCalls.get() == 3, "pair calls=" + pairCalls.get());
            kill(gw);

            // ---- secrets -----------------------------------------------------------------------------------------------
            boolean leaked = false;
            StringBuilder where = new StringBuilder();
            try (var s = Files.walk(run)) {
                for (Path p : (Iterable<Path>) s.filter(Files::isRegularFile)::iterator) {
                    if (p.equals(props) || p.startsWith(install.resolve("runtime"))) continue;
                    if (Files.size(p) > 50_000_000) continue;
                    String c = new String(Files.readAllBytes(p), StandardCharsets.ISO_8859_1);
                    if (c.contains(dms.key)) {
                        leaked = true;
                        where.append(run.relativize(p)).append(' ');
                    }
                }
            }
            result("security: the gateway key appears only in gateway.properties (not in logs or the install folder)", !leaked, where.toString());
            if (MSI) {
                boolean in = false;
                try (var w = Files.walk(install)) {
                    for (Path p : (Iterable<Path>) w.filter(Files::isRegularFile)::iterator) {
                        if (p.startsWith(install.resolve("runtime")) || Files.size(p) > 50_000_000) continue;
                        if (new String(Files.readAllBytes(p), StandardCharsets.ISO_8859_1).contains(dms.key)) in = true;
                    }
                }
                result("security: no key anywhere in the MSI install folder", !in, "");
            }
            Path log = data.resolve("gateway.log");
            result("security: a gateway.log exists and holds no key or pairing code", !Files.exists(log) || (!Files.readString(log).contains(dms.key) && !Files.readString(log).contains("GOOD")), Files.exists(log) ? "checked " + Files.size(log) + " bytes" : "no log file written");
        } finally {
            for (Process p : started) {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly();
            }
            if (MSI && (Files.exists(install.resolve("DMS-Gateway.exe")) || arpEntries() > 0)) {
                System.out.println("cleanup: removing the test MSI install -> exit " + msiexec(v2, true, "msi-cleanup"));
            }
            if (!taskBefore) {
                int[] e = new int[1];
                run(List.of("reg", "delete", RUN, "/v", TASK, "/f"), e); // never leave the test entry behind
                System.out.println("cleanup: sign-in entry present afterwards = " + taskExists());
            }
            fwd.close();
            dms.close();
            escl.close();
        }
        long fail = results.stream().filter(r -> r.startsWith("FAIL")).count();
        System.out.println("SUMMARY: " + (results.size() - fail) + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }
}
