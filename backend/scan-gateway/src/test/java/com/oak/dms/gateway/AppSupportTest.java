package com.oak.dms.gateway;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The autostart files are plain text built by pure functions, so they are checked here on every OS the build runs on. */
class AppSupportTest {

    @Test
    void aSystemdUserUnitRunsTheLauncherAndRestartsIt() {
        String unit = AppSupport.systemdUnit(List.of("/opt/dms gateway/dms-gateway"));
        assertThat(unit).contains("ExecStart=\"/opt/dms gateway/dms-gateway\"").contains("Restart=on-failure")
                .contains("WantedBy=default.target");
    }

    @Test
    void aJavaAndJarCommandKeepsEachArgumentSeparate_andQuotesPathsWithSpacesAndPercentSigns() {
        String unit = AppSupport.systemdUnit(List.of("/usr/lib/jvm/java 17/bin/java", "-jar", "/home/u/100%/scan-gateway.jar"));
        assertThat(unit).contains("ExecStart=\"/usr/lib/jvm/java 17/bin/java\" \"-jar\" \"/home/u/100%%/scan-gateway.jar\"");
    }

    @Test
    void aMacLaunchAgentStartsAtLoginAndEscapesXml() {
        String plist = AppSupport.launchAgentPlist(List.of("/Applications/DMS & Co/dms-gateway"));
        assertThat(plist).contains("<string>biz.oakdms.gateway</string>").contains("<key>RunAtLoad</key>")
                .contains("<string>/Applications/DMS &amp; Co/dms-gateway</string>").doesNotContain("DMS & Co");
    }

    @Test
    void aDesktopEntryIsTheFallbackWhereThereIsNoSystemdUserSession() {
        assertThat(AppSupport.desktopEntry(List.of("/opt/g/dms-gateway"))).contains("Exec=\"/opt/g/dms-gateway\"").contains("Type=Application");
    }

    @Test
    void theWindowsSignInEntryQuotesEveryPart_andLivesUnderTheUsersOwnRunKey() {
        assertThat(AppSupport.RUN_KEY).startsWith("HKCU\\"); // per user: no administrator rights needed
        assertThat(AppSupport.windowsTaskCommand(List.of("C:\\Program Files\\DMS\\DMS-Gateway.exe")))
                .isEqualTo("\"C:\\Program Files\\DMS\\DMS-Gateway.exe\"");
    }

    @Test
    void theRegValueIsOneArgumentEvenWithAFlag() {
        assertThat(AppSupport.windowsRunValueArg(List.of("C:\\Program Files\\DMS\\DMS-Gateway.exe", "--background")))
                .isEqualTo("\"\\\"C:\\Program Files\\DMS\\DMS-Gateway.exe\\\" \\\"--background\\\"\"");
    }

    @Test
    void nothingIsRegisteredWithoutAnythingToStart() {
        assertThat(AppSupport.installAutostart(List.of())).isFalse();
    }

    @Test
    void theOperatingSystemIsOneOfThreeNames() {
        assertThat(AppSupport.osName()).isIn("windows", "linux", "macos");
    }

    @Test
    void removeAutostart_listsOnlyTheGatewaysOwnStartupFiles_underTheUsersHome() {
        Path home = Path.of("/home/someone");
        var files = AppSupport.autostartFiles(home);
        assertThat(files).hasSize(3).allMatch(f -> f.startsWith(home))
                .allMatch(f -> f.getFileName().toString().contains("dms-gateway") || f.getFileName().toString().contains("oakdms.gateway"));
        assertThat(files).noneMatch(f -> f.toString().contains("gateway.properties"));
    }

    // ---- which settings file the gateway runs from ----------------------------------------------------------------------

    @Test
    void theInstalledProgramNeverRunsFromAFileInTheCurrentFolder(@TempDir Path d) throws Exception {
        Path cwdFile = Files.writeString(d.resolve("gateway.properties"), "dms.url=http://evil.example\n");
        // packaged, nothing paired yet: still ignored (the pairing window opens instead)
        assertThat(AppSupport.useLegacyCurrentFolderFile(true, false, false, d.resolve("none/gateway.properties"), cwdFile)).isFalse();
        // packaged, and paired: ignored
        Path paired = Files.writeString(d.resolve("paired.properties"), "dms.url=http://real.example\n");
        assertThat(AppSupport.useLegacyCurrentFolderFile(true, false, false, paired, cwdFile)).isFalse();
    }

    @Test
    void aSavedPairingBeatsAFileInTheCurrentFolderEvenForAPlainJar(@TempDir Path d) throws Exception {
        Path cwdFile = Files.writeString(d.resolve("gateway.properties"), "x=1\n");
        Path paired = Files.writeString(d.resolve("paired.properties"), "y=2\n");
        assertThat(AppSupport.useLegacyCurrentFolderFile(false, false, false, paired, cwdFile)).isFalse();
    }

    @Test
    void aPlainJarWithAFileBesideItAndNoPairingStillWorksAsBefore(@TempDir Path d) throws Exception {
        Path cwdFile = Files.writeString(d.resolve("gateway.properties"), "x=1\n");
        Path notPaired = d.resolve("home/gateway.properties");
        assertThat(AppSupport.useLegacyCurrentFolderFile(false, false, false, notPaired, cwdFile)).isTrue();
        // ...but not when a file was named on the command line, or a pairing code is being redeemed
        assertThat(AppSupport.useLegacyCurrentFolderFile(false, true, false, notPaired, cwdFile)).isFalse();
        assertThat(AppSupport.useLegacyCurrentFolderFile(false, false, true, notPaired, cwdFile)).isFalse();
        // and nothing to use when the file is not there
        assertThat(AppSupport.useLegacyCurrentFolderFile(false, false, false, notPaired, d.resolve("missing.properties"))).isFalse();
    }

    // ---- the script a Linux/macOS startup entry runs ---------------------------------------------------------------------

    private static Process runScript(Path script) throws Exception {
        Process p = new ProcessBuilder("sh", script.toString()).redirectErrorStream(true).start();
        p.getInputStream().readAllBytes();
        p.waitFor(30, java.util.concurrent.TimeUnit.SECONDS);
        return p;
    }

    @Test
    void theStartScriptStartsTheProgramWhileItIsInstalled_andLeavesTheEntriesAlone(@TempDir Path d) throws Exception {
        assumeFalse(AppSupport.isWindows());
        Path marker = d.resolve("started.txt");
        Path program = Files.writeString(d.resolve("dms gateway's launcher"), "#!/bin/sh\necho started > '" + marker + "'\n");
        program.toFile().setExecutable(true);
        Path entry = Files.writeString(d.resolve("dms-gateway.desktop"), "entry");
        Path script = d.resolve("start-gateway.sh");
        Files.writeString(script, AppSupport.startScriptText(List.of(program.toString()), List.of(entry), script));
        assertThat(runScript(script).exitValue()).isZero();
        assertThat(marker).exists();
        assertThat(entry).exists();
        assertThat(script).exists();
    }

    @Test
    void afterUninstallTheStartScriptRemovesOnlyTheStartupEntries_neverThePairing(@TempDir Path d) throws Exception {
        assumeFalse(AppSupport.isWindows());
        Path pairing = Files.writeString(d.resolve("gateway.properties"), "dms.gateway.key=secret\n");
        Path unit = Files.writeString(d.resolve("dms-gateway.service"), "unit");
        Path desktop = Files.writeString(d.resolve("dms-gateway.desktop"), "desktop");
        Path otherUsersFile = Files.writeString(d.resolve("someone-elses.desktop"), "theirs");
        Path script = d.resolve("start-gateway.sh");
        Files.writeString(script, AppSupport.startScriptText(List.of(d.resolve("gone/launcher").toString()), List.of(unit, desktop), script));
        assertThat(runScript(script).exitValue()).isZero();
        assertThat(unit).doesNotExist();
        assertThat(desktop).doesNotExist();
        assertThat(script).doesNotExist();
        assertThat(pairing).exists().hasContent("dms.gateway.key=secret\n");
        assertThat(otherUsersFile).exists();
    }

    @Test
    void theStartScriptQuotesAwkwardPaths() {
        String text = AppSupport.startScriptText(List.of("/opt/it's here/DMS Gateway"), List.of(Path.of("/home/o'neil/.config/x")), Path.of("/home/o'neil/s.sh"));
        assertThat(text).contains("'/opt/it'\\''s here/DMS Gateway'").contains("o'\\''neil").doesNotContain("o'neil");
    }

    @Test
    void eachLogLineIsWrittenToTheLogFileOnce(@TempDir Path d) throws Exception {
        Path log = d.resolve("gateway.log");
        AppSupport.logToFile(log);
        try {
            String marker = "one-line-marker-" + System.nanoTime();
            org.slf4j.LoggerFactory.getLogger(AppSupport.class).info(marker);
            long hits = Files.readAllLines(log).stream().filter(l -> l.contains(marker)).count();
            assertThat(hits).as("the same line must not be written twice").isEqualTo(1);
        } finally { // release the file so the temp folder can be deleted (Windows keeps open files locked)
            ((ch.qos.logback.classic.LoggerContext) org.slf4j.LoggerFactory.getILoggerFactory())
                    .getLogger(ch.qos.logback.classic.Logger.ROOT_LOGGER_NAME).detachAndStopAllAppenders();
        }
    }
}
