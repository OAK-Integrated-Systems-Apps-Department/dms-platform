package com.oak.dms.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;

public final class GatewayMain {
    private static final Logger log = LoggerFactory.getLogger(GatewayMain.class);

    /** Held for the life of the process so that only one gateway runs per user. */
    private static java.nio.channels.FileLock instanceLock;
    /** A file the app drops beside its settings to ask the running gateway to stop, so a new connection can take over. */
    static final String RESTART_REQUEST = "gateway.restart";

    private GatewayMain() {
    }

    /** The DMS address saved in a settings file, for showing to the user. */
    static String currentUrl(Path file) {
        try {
            for (String line : Files.readAllLines(file)) {
                if (line.startsWith("dms.url=")) {
                    return line.substring("dms.url=".length()).strip();
                }
            }
        } catch (java.io.IOException e) {
            // fall through
        }
        return "DMS";
    }

    /** Stops this gateway when the app asks for it (after someone connected the PC to a different DMS). */
    private static void watchForRestartRequest(Path dir) {
        Thread t = new Thread(() -> {
            Path request = dir.resolve(RESTART_REQUEST);
            while (true) {
                try {
                    Thread.sleep(2000);
                    if (Files.exists(request)) {
                        Files.deleteIfExists(request);
                        log.info("Connected to a different DMS from the app window; this gateway is stopping so the new connection can start.");
                        System.exit(0);
                    }
                } catch (InterruptedException e) {
                    return;
                } catch (java.io.IOException e) {
                    // try again on the next round
                }
            }
        }, "gateway-restart-watch");
        t.setDaemon(true);
        t.start();
    }

    private static void notify(String message) {
        if (GraphicsEnvironment.isHeadless()) {
            System.err.println(message);
        } else {
            javax.swing.JOptionPane.showMessageDialog(null, message);
        }
    }

    /**
     * Usage: {@code java -jar scan-gateway.jar [gateway.properties]} (or env GATEWAY_CONFIG) for a configured gateway, or
     * with no arguments: use ./gateway.properties if there is one, otherwise the app's own folder; and if that holds no
     * settings yet, open the connect window (or, without a screen, take {@code --pair CODE --url URL}).
     */
    public static void main(String[] args) throws Exception {
        String explicit = null;
        String pairCode = null;
        String pairUrl = null;
        boolean autostart = false;
        boolean background = false; // started by sign-in: stay quiet, do not open any window
        if (java.util.Arrays.asList(args).contains("--remove-autostart")) { // run by the uninstall steps; keeps the pairing
            boolean ok = AppSupport.removeAutostart();
            System.out.println(ok ? "The gateway will no longer start when you sign in. Its pairing was kept."
                    : "Could not remove every startup entry; see the uninstall notes.");
            System.exit(ok ? 0 : 1);
        }
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--pair" -> pairCode = i + 1 < args.length ? args[++i] : null;
                case "--url" -> pairUrl = i + 1 < args.length ? args[++i] : null;
                case "--autostart" -> autostart = true;
                case "--background" -> background = true;
                default -> explicit = args[i];
            }
        }
        if (explicit == null) {
            explicit = System.getenv("GATEWAY_CONFIG");
        }
        Path file;
        if (explicit != null) {
            file = Path.of(explicit);
        } else if (AppSupport.useLegacyCurrentFolderFile(AppSupport.isPackaged(), false, pairCode != null,
                AppSupport.homeDir().resolve("gateway.properties"), Path.of("gateway.properties"))) {
            file = Path.of("gateway.properties"); // plain `java -jar` with a file beside it and nothing paired: as before
        } else {
            Path dir = AppSupport.homeDir();
            file = dir.resolve("gateway.properties");
            boolean canShowWindow = !GraphicsEnvironment.isHeadless() && pairCode == null && !background;
            instanceLock = AppSupport.lockSingleInstance(dir);
            if (instanceLock == null) {
                // The gateway is already running, usually in the background with no window. Opening the app again is how
                // someone checks, or changes, what it is connected to.
                if (!canShowWindow || !Files.isReadable(file)) {
                    notify("DMS Scan Gateway is already running on this PC.");
                    return;
                }
                String before = Files.readString(file);
                PairingWindow.showConnected(dir, currentUrl(file), file).get();
                if (Files.isReadable(file) && Files.readString(file).equals(before)) {
                    return; // kept as it was: the copy that is already running carries on
                }
                // A new connection was saved, or this PC was disconnected (the settings file is gone). Ask the running copy to stop, then take over with the new settings.
                Files.writeString(dir.resolve(RESTART_REQUEST), "restart");
                for (int i = 0; i < 60 && instanceLock == null; i++) {
                    Thread.sleep(500);
                    instanceLock = AppSupport.lockSingleInstance(dir);
                }
                if (instanceLock == null) {
                    notify("The change was saved, but the gateway that was running did not stop. "
                            + "Sign out and back in, or restart this PC.");
                    return;
                }
                AppSupport.logToFile(dir.resolve("gateway.log"));
            } else {
                AppSupport.logToFile(dir.resolve("gateway.log"));
                Files.deleteIfExists(dir.resolve(RESTART_REQUEST));
                if (canShowWindow && Files.isReadable(file)) {
                    // Opened by hand on a PC that is already connected: show what it is connected to, and let them change it.
                    PairingWindow.showConnected(dir, currentUrl(file), file).get();
                }
            }
            if (pairCode != null) {
                try {
                    Pairing.Result r = Pairing.redeem(pairUrl == null ? "" : pairUrl, pairCode, pairUrl != null && Pairing.isInsecure(pairUrl));
                    Pairing.save(dir, pairUrl, r.key(), Pairing.isInsecure(pairUrl));
                    System.out.println("Paired as \"" + r.label() + "\".");
                    if (autostart) {
                        boolean auto = AppSupport.installAutostart();
                        log.info(auto ? "Paired; it will start when you sign in." : "Paired, but start at sign-in could not be set up.");
                        System.out.println(auto ? "It will start when you sign in."
                                : "Could not set it to start automatically; start it yourself after a restart.");
                    }
                } catch (Pairing.PairingException e) {
                    System.err.println(e.getMessage());
                    System.exit(2);
                }
            } else if (!Files.isReadable(file)) {
                if (GraphicsEnvironment.isHeadless()) {
                    System.err.println("No settings yet. Run: java -jar scan-gateway.jar --pair CODE --url https://your-dms");
                    System.exit(2);
                }
                file = PairingWindow.show(dir, pairUrl).get();
            }
        }
        if (!Files.isReadable(file)) {
            System.err.println("Configuration file not found: " + file.toAbsolutePath());
            System.exit(2);
        }
        GatewayConfig config;
        try {
            config = GatewayConfig.load(file, System.getenv());
        } catch (ConfigException e) {
            System.err.println("Invalid configuration: " + e.getMessage());
            System.exit(2);
            return;
        }
        GatewayService service = new GatewayService(config);
        CountDownLatch stop = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            service.close();
            stop.countDown();
        }, "gateway-shutdown"));
        service.start();
        if (instanceLock != null) {
            watchForRestartRequest(AppSupport.homeDir());
        }
        log.info("Gateway running. Press Ctrl+C to stop.");
        stop.await();
    }
}
