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
        SwingUtilities.invokeLater(() -> build(dir, presetUrl, done));
        return done;
    }

    private static void build(Path dir, String presetUrl, CompletableFuture<Path> done) {
        JFrame f = new JFrame("DMS Scan Gateway");
        f.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        JTextField url = new JTextField(presetUrl == null ? "" : presetUrl, 28);
        JTextField code = new JTextField(12);
        code.setFont(code.getFont().deriveFont(Font.BOLD, 18f));
        JCheckBox auto = new JCheckBox("Start automatically when I sign in", true);
        JLabel status = new JLabel(" ");
        JButton connect = new JButton("Connect");

        JPanel p = new JPanel(new GridBagLayout());
        p.setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.anchor = GridBagConstraints.WEST;
        c.insets = new Insets(3, 0, 3, 0);
        c.fill = GridBagConstraints.HORIZONTAL;
        JLabel title = new JLabel("Connect this PC to DMS");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 16f));
        p.add(title, c);
        p.add(new JLabel("<html>In DMS, open <b>Scanners</b> and click <b>Connect an office</b>.<br>Type the DMS address and the code it shows.</html>"), c);
        p.add(new JLabel("DMS address"), c);
        p.add(url, c);
        p.add(new JLabel("Pairing code"), c);
        p.add(code, c);
        p.add(auto, c);
        p.add(status, c);
        c.fill = GridBagConstraints.NONE;
        c.anchor = GridBagConstraints.EAST;
        p.add(connect, c);
        f.setContentPane(p);
        f.getRootPane().setDefaultButton(connect);
        f.pack();
        f.setLocationRelativeTo(null);

        connect.addActionListener(e -> {
            String u = url.getText().strip();
            String k = code.getText().strip();
            if (u.isEmpty() || k.isEmpty()) {
                status.setText("Enter the DMS address and the code.");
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
        f.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosing(java.awt.event.WindowEvent e) {
                System.exit(0);
            }
        });
        f.setVisible(true);
    }

    private static String escape(String s) {
        return s == null ? "Something went wrong." : s.replace("&", "&amp;").replace("<", "&lt;");
    }
}
