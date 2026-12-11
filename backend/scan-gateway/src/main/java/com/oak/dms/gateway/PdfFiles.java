package com.oak.dms.gateway;

import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Small file helpers shared by the adapters, the spool and the watcher. */
public final class PdfFiles {
    private PdfFiles() {
    }

    /** Starts with %PDF- and the last kilobyte holds %%EOF. Cheap proof that the writer finished. */
    public static boolean looksComplete(Path file) {
        try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "r")) {
            long len = f.length();
            if (len < 16) {
                return false;
            }
            byte[] head = new byte[5];
            f.readFully(head);
            if (!new String(head, StandardCharsets.ISO_8859_1).equals("%PDF-")) {
                return false;
            }
            int n = (int) Math.min(1024, len);
            byte[] tail = new byte[n];
            f.seek(len - n);
            f.readFully(tail);
            return new String(tail, StandardCharsets.ISO_8859_1).contains("%%EOF");
        } catch (IOException e) {
            return false;
        }
    }

    public static String sha256(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Header-safe filename: the server only needs a hint for the title. */
    public static String safeName(String name) {
        String s = name == null ? "scan.pdf" : name.replaceAll("[^A-Za-z0-9._ -]", "_");
        return s.length() > 150 ? s.substring(s.length() - 150) : s;
    }
}
