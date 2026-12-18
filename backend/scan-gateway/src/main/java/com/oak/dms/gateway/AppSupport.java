package com.oak.dms.gateway;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.core.FileAppender;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;

/** What the interactive "app" mode needs: where its settings live, one running copy only, autostart, a log file. */
final class AppSupport {

    private AppSupport() {
    }

    /**
     * Where the pairing key and settings live: %LOCALAPPDATA%\DMS-Gateway-Data on Windows, ~/.dms-gateway elsewhere. It is
     * deliberately NOT the folder a per-user .msi installs into (%LOCALAPPDATA%\DMS-Gateway), so installing, upgrading or
     * removing the program can never touch the credentials.
     */
    static Path homeDir() {
        String local = System.getenv("LOCALAPPDATA");
        if (local != null && !local.isBlank()) {
            return Path.of(local, "DMS-Gateway-Data");
        }
        return Path.of(System.getProperty("user.home"), ".dms-gateway");
    }

    /** True when started by the installed launcher (jpackage sets this); false for a plain {@code java -jar}. */
    static boolean isPackaged() {
        String app = System.getProperty("jpackage.app-path");
        return app != null && !app.isBlank();
    }

    /**
     * Whether to run from a {@code gateway.properties} in the CURRENT folder (the pre-installer way of running the jar).
     * Only for a plain {@code java -jar}, with nothing named on the command line or in GATEWAY_CONFIG, no pairing in
     * progress, and NO pairing already saved: a saved pairing always wins, and the installed program never looks at the
     * current folder at all (a launcher's working folder is not something the gateway should trust).
     */
    static boolean useLegacyCurrentFolderFile(boolean packaged, boolean namedExplicitly, boolean pairing, Path pairedFile, Path currentFolderFile) {
        return !packaged && !namedExplicitly && !pairing && !Files.isReadable(pairedFile) && Files.isReadable(currentFolderFile);
    }

    /** Holds an exclusive lock for the life of the process; null when another copy already holds it. */
    static FileLock lockSingleInstance(Path dir) throws IOException {
        Files.createDirectories(dir);
        FileChannel ch = FileChannel.open(dir.resolve("gateway.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            FileLock lock = ch.tryLock();
            if (lock == null) {
                ch.close();
            }
            return lock;
        } catch (java.nio.channels.OverlappingFileLockException e) {
            ch.close();
            return null;
        }
    }

    static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    static boolean isMac() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
    }

    /** "windows", "linux" or "macos", for the heartbeat. */
    static String osName() {
        return isWindows() ? "windows" : isMac() ? "macos" : "linux";
    }

    /** The version in the jar's manifest; null when run from an IDE or a test. */
    static String version() {
        return GatewayMain.class.getPackage() == null ? null : GatewayMain.class.getPackage().getImplementationVersion();
    }

    /**
     * The command that starts this gateway again: the packaged app ({@code jpackage.app-path}, set by the .exe launcher),
     * a launcher script ({@code DMS_GATEWAY_LAUNCHER}, set by the Linux/macOS package), or this Java and jar.
     * Empty when none applies (an IDE or a test).
     */
    static java.util.List<String> launcherCommand() {
        String app = System.getProperty("jpackage.app-path");
        if (app != null && !app.isBlank()) {
            return java.util.List.of(app);
        }
        String script = System.getenv("DMS_GATEWAY_LAUNCHER");
        if (script != null && !script.isBlank()) {
            return java.util.List.of(script);
        }
        try {
            Path jar = Path.of(GatewayMain.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (!Files.isRegularFile(jar)) {
                return java.util.List.of();
            }
            Path bin = Path.of(System.getProperty("java.home"), "bin");
            Path javaBin = isWindows() && Files.exists(bin.resolve("javaw.exe")) ? bin.resolve("javaw.exe") : bin.resolve(isWindows() ? "java.exe" : "java");
            return java.util.List.of(javaBin.toString(), "-jar", jar.toString());
        } catch (URISyntaxException | RuntimeException e) {
            return java.util.List.of();
        }
    }

    /** Registers the gateway to start when the user signs in. Returns false if it could not (the app says so). */
    static boolean installAutostart() {
        java.util.List<String> command = launcherCommand();
        if (command.isEmpty()) {
            return installAutostart(command);
        }
        java.util.List<String> background = new java.util.ArrayList<>(command);
        background.add("--background"); // started by sign-in: run quietly, no window
        return installAutostart(background);
    }

    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(AppSupport.class);
    /** Where Windows looks for programs to start when this user signs in. */
    static final String RUN_KEY = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run";
    static final String RUN_VALUE = "DMS Scan Gateway";

    static boolean installAutostart(java.util.List<String> programCommand) {
        java.util.List<String> command = programCommand;
        if (command.isEmpty()) {
            LOG.warn("Start at sign-in was NOT set up: the gateway could not work out the command that starts it (not run from an installed package?)");
            return false;
        }
        LOG.info("Setting the gateway to start at sign-in with: {}", command);
        try {
            if (isWindows()) {
                // A per-user Run entry: needs no administrator rights (a scheduled task with a logon trigger does) and is the
                // usual way for a program installed for one user to start when that user signs in.
                Process p = new ProcessBuilder("reg", "add", RUN_KEY, "/v", RUN_VALUE, "/t", "REG_SZ", "/d",
                        windowsRunValueArg(command), "/f").redirectErrorStream(true).start();
                String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip();
                int code = p.waitFor();
                if (code != 0) {
                    LOG.warn("Start at sign-in was NOT set up: reg exited {} {}", code, out);
                }
                return code == 0;
            }
            Path home = Path.of(System.getProperty("user.home"));
            Path script = startScript(homeDir());
            Files.createDirectories(script.getParent());
            Files.writeString(script, startScriptText(command, autostartFiles(home), script));
            script.toFile().setExecutable(true, false);
            command = java.util.List.of("/bin/sh", script.toString()); // every entry runs the script, never the program directly
            if (isMac()) {
                Path plist = home.resolve("Library/LaunchAgents/biz.oakdms.gateway.plist");
                Files.createDirectories(plist.getParent());
                Files.writeString(plist, launchAgentPlist(command));
                return true; // launchd loads it at the next sign-in
            }
            Path unit = home.resolve(".config/systemd/user/dms-gateway.service");
            Files.createDirectories(unit.getParent());
            Files.writeString(unit, systemdUnit(command));
            if (runQuietly("systemctl", "--user", "enable", "dms-gateway.service")) {
                return true;
            }
            Path desktop = home.resolve(".config/autostart/dms-gateway.desktop"); // desktops without systemd --user
            Files.createDirectories(desktop.getParent());
            Files.writeString(desktop, desktopEntry(command));
            return true;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** The script the startup entries run (Linux and macOS): it lives in the gateway's own folder, next to the pairing. */
    static Path startScript(Path dataDir) {
        return dataDir.resolve("start-gateway.sh");
    }

    private static String shQuote(String arg) {
        return "'" + arg.replace("'", "'\\''") + "'";
    }

    /**
     * What a Linux/macOS startup entry runs. It starts the gateway if the program is still installed. If the package was
     * removed it instead tidies up THIS user's own startup entries (the files in {@code entries}, never the pairing) and exits
     * normally, so a removed package does not leave an entry failing at every sign-in.
     */
    static String startScriptText(java.util.List<String> command, java.util.List<Path> entries, Path script) {
        String launch = command.stream().map(AppSupport::shQuote).collect(java.util.stream.Collectors.joining(" "));
        String files = java.util.stream.Stream.concat(entries.stream(), java.util.stream.Stream.of(script))
                .map(f -> shQuote(f.toString())).collect(java.util.stream.Collectors.joining(" "));
        return "#!/bin/sh\n# Written by DMS Gateway so the program starts when you sign in. Safe to delete.\n"
                + "if [ -x " + shQuote(command.get(0)) + " ]; then exec " + launch + "; fi\n"
                + "# the program was uninstalled: remove this user's startup entries for it (the pairing is not touched)\n"
                + "systemctl --user disable dms-gateway.service >/dev/null 2>&1\n"
                + "launchctl remove biz.oakdms.gateway >/dev/null 2>&1\n"
                + "rm -f " + files + "\n"
                + "exit 0\n";
    }

    /** The per-user startup files {@link #installAutostart} may have written (Linux and macOS), under {@code home}. */
    static java.util.List<Path> autostartFiles(Path home) {
        return java.util.List.of(home.resolve(".config/systemd/user/dms-gateway.service"), home.resolve(".config/autostart/dms-gateway.desktop"),
                home.resolve("Library/LaunchAgents/biz.oakdms.gateway.plist"));
    }

    /**
     * Undoes {@link #installAutostart}: used before uninstalling the package. Only the startup entry goes - the pairing
     * key in the gateway's own folder is kept, so a reinstall or an upgrade stays paired. Returns false if something that
     * existed could not be removed.
     */
    static boolean removeAutostart() {
        boolean ok = true;
        try {
            if (isWindows()) {
                Process p = new ProcessBuilder("reg", "delete", RUN_KEY, "/v", RUN_VALUE, "/f").redirectErrorStream(true).start();
                p.getInputStream().readAllBytes();
                p.waitFor(); // non-zero simply means there was no entry
                return true;
            }
            if (!isMac()) {
                runQuietly("systemctl", "--user", "disable", "--now", "dms-gateway.service");
            }
            for (Path f : java.util.stream.Stream.concat(autostartFiles(Path.of(System.getProperty("user.home"))).stream(),
                    java.util.stream.Stream.of(startScript(homeDir()))).toList()) {
                try {
                    Files.deleteIfExists(f);
                } catch (IOException e) {
                    ok = false;
                }
            }
            return ok;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static boolean runQuietly(String... cmd) throws IOException, InterruptedException {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            return p.waitFor() == 0;
        } catch (IOException notInstalled) {
            return false;
        }
    }

    // The file contents are built by plain functions so they can be tested on any OS.

    /**
     * The value as ONE argument for {@code reg add /d}: wrapped in quotes with the inner quotes escaped. Without this reg
     * splits {@code "exe" "--background"} into two arguments and fails with "Invalid syntax".
     */
    static String windowsRunValueArg(java.util.List<String> command) {
        return "\"" + windowsTaskCommand(command).replace("\"", "\\\"") + "\"";
    }

    static String windowsTaskCommand(java.util.List<String> command) {
        return command.stream().map(c -> "\"" + c + "\"").collect(java.util.stream.Collectors.joining(" "));
    }

    /** One argument, quoted for a systemd ExecStart / .desktop Exec line. */
    private static String quoted(String arg) {
        return "\"" + arg.replace("\\", "\\\\").replace("\"", "\\\"").replace("%", "%%") + "\"";
    }

    static String systemdUnit(java.util.List<String> command) {
        return "[Unit]\nDescription=DMS scan gateway\nAfter=network-online.target\n\n[Service]\nExecStart="
                + command.stream().map(AppSupport::quoted).collect(java.util.stream.Collectors.joining(" "))
                + "\nRestart=on-failure\nRestartSec=10\n\n[Install]\nWantedBy=default.target\n";
    }

    static String desktopEntry(java.util.List<String> command) {
        return "[Desktop Entry]\nType=Application\nName=DMS scan gateway\nExec="
                + command.stream().map(AppSupport::quoted).collect(java.util.stream.Collectors.joining(" ")) + "\nTerminal=false\n";
    }

    static String launchAgentPlist(java.util.List<String> command) {
        StringBuilder args = new StringBuilder();
        for (String c : command) {
            args.append("    <string>").append(c.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")).append("</string>\n");
        }
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                + "<plist version=\"1.0\">\n<dict>\n  <key>Label</key>\n  <string>biz.oakdms.gateway</string>\n"
                + "  <key>ProgramArguments</key>\n  <array>\n" + args + "  </array>\n"
                + "  <key>RunAtLoad</key>\n  <true/>\n  <key>KeepAlive</key>\n  <dict>\n    <key>SuccessfulExit</key>\n    <false/>\n  </dict>\n</dict>\n</plist>\n";
    }

    /** Sends the gateway's log to a file: the app is started without a console. */
    static void logToFile(Path file) {
        LoggerContext ctx = (LoggerContext) LoggerFactory.getILoggerFactory();
        PatternLayoutEncoder enc = new PatternLayoutEncoder();
        enc.setContext(ctx);
        enc.setPattern("%d{yyyy-MM-dd'T'HH:mm:ss.SSSXXX} %-5level [%thread] %logger{20} - %msg%n");
        enc.start();
        FileAppender<ch.qos.logback.classic.spi.ILoggingEvent> app = new FileAppender<>();
        app.setContext(ctx);
        app.setFile(file.toString());
        app.setAppend(true);
        app.setEncoder(enc);
        app.start();
        // Root only: a logger under it is additive, so adding the appender to both wrote every line twice.
        ctx.getLogger(Logger.ROOT_LOGGER_NAME).addAppender(app);
    }
}
