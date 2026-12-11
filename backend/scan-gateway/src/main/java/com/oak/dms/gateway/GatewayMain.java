package com.oak.dms.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;

public final class GatewayMain {
    private static final Logger log = LoggerFactory.getLogger(GatewayMain.class);

    private GatewayMain() {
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
            java.nio.channels.FileLock lock = AppSupport.lockSingleInstance(dir);
            if (lock == null) {
                notify("DMS Scan Gateway is already running on this PC.");
                return;
            }
            AppSupport.logToFile(dir.resolve("gateway.log"));
            file = dir.resolve("gateway.properties");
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
        log.info("Gateway running. Press Ctrl+C to stop.");
        stop.await();
    }
}
