package com.oak.dms.gateway;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Minimal JPEG to PDF assembler: one page per JPEG, the JPEG bytes embedded untouched (DCTDecode), so no image library is
 * needed and nothing is re-encoded. Supports grayscale and RGB JPEGs, which is what scanners produce.
 */
public final class JpegPdfWriter {
    private JpegPdfWriter() {
    }

    record JpegInfo(int width, int height, int components) {
    }

    public static void write(List<Path> jpegs, int dpi, Path out) throws IOException {
        if (jpegs.isEmpty()) {
            throw new IOException("No pages");
        }
        List<JpegInfo> infos = new ArrayList<>();
        for (Path p : jpegs) {
            infos.add(inspect(p));
        }
        int n = jpegs.size();
        try (OutputStream raw = new BufferedOutputStream(Files.newOutputStream(out), 64 * 1024)) {
            Counter c = new Counter(raw);
            long[] offsets = new long[3 + 3 * n];
            c.write("%PDF-1.4\n%\u00e2\u00e3\u00cf\u00d3\n");
            offsets[1] = c.pos;
            c.write("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
            offsets[2] = c.pos;
            StringBuilder kids = new StringBuilder();
            for (int i = 0; i < n; i++) {
                kids.append(3 + 3 * i).append(" 0 R ");
            }
            c.write("2 0 obj\n<< /Type /Pages /Count " + n + " /Kids [" + kids + "] >>\nendobj\n");
            for (int i = 0; i < n; i++) {
                JpegInfo info = infos.get(i);
                int pageObj = 3 + 3 * i;
                int contentObj = pageObj + 1;
                int imageObj = pageObj + 2;
                String w = pts(info.width(), dpi);
                String h = pts(info.height(), dpi);
                offsets[pageObj] = c.pos;
                c.write(pageObj + " 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + w + " " + h + "] /Resources << /XObject << /Im0 "
                        + imageObj + " 0 R >> >> /Contents " + contentObj + " 0 R >>\nendobj\n");
                String content = "q " + w + " 0 0 " + h + " 0 0 cm /Im0 Do Q";
                offsets[contentObj] = c.pos;
                c.write(contentObj + " 0 obj\n<< /Length " + content.length() + " >>\nstream\n" + content + "\nendstream\nendobj\n");
                offsets[imageObj] = c.pos;
                long len = Files.size(jpegs.get(i));
                String cs = info.components() == 1 ? "/DeviceGray" : "/DeviceRGB";
                c.write(imageObj + " 0 obj\n<< /Type /XObject /Subtype /Image /Width " + info.width() + " /Height " + info.height()
                        + " /ColorSpace " + cs + " /BitsPerComponent 8 /Filter /DCTDecode /Length " + len + " >>\nstream\n");
                try (InputStream in = Files.newInputStream(jpegs.get(i))) {
                    byte[] buf = new byte[64 * 1024];
                    int r;
                    while ((r = in.read(buf)) > 0) {
                        c.write(buf, r);
                    }
                }
                c.write("\nendstream\nendobj\n");
            }
            long xref = c.pos;
            StringBuilder x = new StringBuilder("xref\n0 " + offsets.length + "\n0000000000 65535 f \n");
            for (int i = 1; i < offsets.length; i++) {
                x.append(String.format(Locale.ROOT, "%010d 00000 n \n", offsets[i]));
            }
            x.append("trailer\n<< /Size ").append(offsets.length).append(" /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
            c.write(x.toString());
            raw.flush();
        }
    }

    private static String pts(int px, int dpi) {
        return String.format(Locale.ROOT, "%.2f", px * 72.0 / Math.max(1, dpi));
    }

    static JpegInfo inspect(Path file) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            if (in.readUnsignedByte() != 0xFF || in.readUnsignedByte() != 0xD8) {
                throw new IOException("Not a JPEG");
            }
            while (true) {
                int b = in.readUnsignedByte();
                while (b != 0xFF) {
                    b = in.readUnsignedByte();
                }
                int marker = in.readUnsignedByte();
                while (marker == 0xFF) {
                    marker = in.readUnsignedByte();
                }
                if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD8)) {
                    continue;
                }
                int len = in.readUnsignedShort();
                boolean sof = marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC;
                if (sof) {
                    in.readUnsignedByte();
                    int h = in.readUnsignedShort();
                    int w = in.readUnsignedShort();
                    int comps = in.readUnsignedByte();
                    if (comps != 1 && comps != 3) {
                        throw new IOException("Unsupported JPEG components: " + comps);
                    }
                    return new JpegInfo(w, h, comps);
                }
                in.skipNBytes(len - 2);
            }
        }
    }

    private static final class Counter {
        final OutputStream out;
        long pos;

        Counter(OutputStream out) {
            this.out = out;
        }

        void write(String s) throws IOException {
            byte[] b = s.getBytes(StandardCharsets.ISO_8859_1);
            write(b, b.length);
        }

        void write(byte[] b, int len) throws IOException {
            out.write(b, 0, len);
            pos += len;
        }
    }
}
