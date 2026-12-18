package com.oak.dms.gateway;

import javax.swing.*;
import java.awt.*;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

/** The first-run window: DMS address + pairing code, Connect. Completes with the saved settings file, or never (closed). */
final class PairingWindow {

    private PairingWindow() {
    }

    static CompletableFuture<Path> show(Path dir, String presetUrl) {
        CompletableFuture<Path> done = new CompletableFuture<>();
        SwingUtilities.invokeLater(() -> build(dir, presetUrl, done, null, null));
        return done;
    }

    /**
     * For a PC that is already connected: says which DMS it is connected to and lets the user either keep that or connect
     * to a different DMS with a new code. Completes with the settings file to run with (the existing one when kept, the new
     * one after a new connection). Closing the window keeps the current connection.
     */
    static CompletableFuture<Path> showConnected(Path dir, String currentUrl, Path existing) {
        CompletableFuture<Path> done = new CompletableFuture<>();
        SwingUtilities.invokeLater(() -> build(dir, null, done, currentUrl, existing));
        return done;
    }

    private static void build(Path dir, String presetUrl, CompletableFuture<Path> done, String currentUrl, Path existing) {
        boolean connected = currentUrl != null;
        JFrame f = new JFrame("iDocs Gateway");
        f.setResizable(false); // no maximize button: a small fixed window
        java.net.URL icon = PairingWindow.class.getResource("/app-icon.png");
        if (icon != null) {
            f.setIconImage(new ImageIcon(icon).getImage()); // the iDocs icon, not Java's cup
        }
        f.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        JTextField url = new JTextField(presetUrl == null ? "" : presetUrl, 28);
        JTextField code = new JTextField(12);
        code.setFont(code.getFont().deriveFont(Font.BOLD, 18f));
        JCheckBox auto = new JCheckBox("Start automatically when I sign in", true);
        JLabel status = new JLabel(" ");
        JButton connect = new JButton(connected ? "Connect to this iDocs" : "Connect");
        JButton keep = new JButton("Keep current connection");
        JButton disconnect = new JButton("Disconnect this PC");

        JPanel p = new JPanel(new GridBagLayout());
        p.setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.anchor = GridBagConstraints.WEST;
        c.insets = new Insets(3, 0, 3, 0);
        c.fill = GridBagConstraints.HORIZONTAL;
        JLabel title = new JLabel(connected ? "This PC is connected to iDocs" : "Connect this PC to iDocs");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 16f));
        p.add(title, c);
        if (connected) {
            p.add(new JLabel("<html>Connected to <b>" + escape(currentUrl) + "</b>. The gateway keeps running in the background.<br><br>"
                    + "To connect to a <b>different iDocs</b>: in that iDocs open <b>Scanners</b>, click <b>Connect a gateway</b>,<br>"
                    + "then type its address and the code here. Or click <b>Disconnect this PC</b> to start again with a new code.</html>"), c);
        } else {
            p.add(new JLabel("<html>In iDocs, open <b>Scanners</b> and click <b>Connect a gateway</b>.<br>Type the iDocs address and the code it shows.</html>"), c);
        }
        p.add(new JLabel("iDocs address"), c);
        p.add(url, c);
        p.add(new JLabel("Pairing code"), c);
        p.add(code, c);
        p.add(auto, c);
        p.add(status, c);
        c.fill = GridBagConstraints.NONE;
        c.anchor = GridBagConstraints.EAST;
        if (connected) {
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
            buttons.add(disconnect);
            buttons.add(keep);
            buttons.add(connect);
            p.add(buttons, c);
        } else {
            p.add(connect, c);
        }
        f.setContentPane(p);
        f.getRootPane().setDefaultButton(connect);
        f.pack();
        f.setLocationRelativeTo(null);

        connect.addActionListener(e -> {
            String u = url.getText().strip();
            String k = code.getText().strip();
            if (u.isEmpty() || k.isEmpty()) {
                status.setText("Enter the iDocs address and the code.");
                return;
            }
            boolean insecure = Pairing.isInsecure(u);
            if (insecure && JOptionPane.showConfirmDialog(f, "This address is not https, so the key will travel unencrypted.\n"
                    + "Only continue on a private network you trust.", "Not encrypted", JOptionPane.OK_CANCEL_OPTION,
                    JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) {
                return;
            }
            connect.setEnabled(false);
            status.setText("Connecting...");
            new SwingWorker<Path, Void>() {
                @Override
                protected Path doInBackground() throws Exception {
                    Pairing.Result r = Pairing.redeem(u, k, insecure);
                    return Pairing.save(dir, u, r.key(), insecure);
                }

                @Override
                protected void done() {
                    try {
                        Path file = get();
                        if (auto.isSelected() && !AppSupport.installAutostart()) {
                            JOptionPane.showMessageDialog(f, "Connected, but this PC would not let the gateway start automatically.\n"
                                    + "You can open this app again after a restart.");
                        }
                        f.dispose();
                        done.complete(file);
                    } catch (Exception ex) {
                        Throwable t = ex.getCause() == null ? ex : ex.getCause();
                        status.setText("<html><font color='#b00020'>" + escape(t.getMessage()) + "</font></html>");
                        connect.setEnabled(true);
                    }
                }
            }.execute();
        });
        disconnect.addActionListener(e -> {
            if (JOptionPane.showConfirmDialog(f, "Disconnect this PC from " + currentUrl + "?\n"
                    + "Scanning from this PC into iDocs stops until you connect it again with a new code.",
                    "Disconnect", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) {
                return;
            }
            try {
                // Moved aside, not deleted: the old settings stay in gateway.properties.old if someone needs them back.
                java.nio.file.Files.move(existing, existing.resolveSibling("gateway.properties.old"),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (java.io.IOException ex) {
                status.setText("<html><font color='#b00020'>Could not disconnect: " + escape(ex.getMessage()) + "</font></html>");
                return;
            }
            f.dispose();
            done.complete(existing); // the file is gone: the caller sees that and asks for a new code
        });
        keep.addActionListener(e -> {
            f.dispose();
            done.complete(existing);
        });
        f.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosing(java.awt.event.WindowEvent e) {
                if (connected) {
                    f.dispose();
                    done.complete(existing); // closing the window leaves things as they were
                } else {
                    System.exit(0);
                }
            }
        });
        f.setVisible(true);
    }

    private static String escape(String s) {
        return s == null ? "Something went wrong." : s.replace("&", "&amp;").replace("<", "&lt;");
    }
}
