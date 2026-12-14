package com.oak.dms.gateway;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** A minimal eSCL device. Behaviour is chosen with {@link #mode}. */
class FakeEscl implements AutoCloseable {
    enum Mode { PAGES, JAM_AFTER_FIRST, SLOW, EMPTY_FEEDER }

    final HttpServer server;
    final String url;
    volatile Mode mode = Mode.PAGES;
    volatile int pageCount = 2;
    volatile boolean pdfSupported = false;
    volatile boolean deleted;
    final AtomicInteger served = new AtomicInteger();

    FakeEscl() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/eSCL/", this::handle);
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/eSCL";
    }

    static String capsXml(boolean pdf) {
        return "<?xml version=\"1.0\"?><scan:ScannerCapabilities xmlns:scan=\"http://schemas.hp.com/imaging/escl/2011/05/03\" "
                + "xmlns:pwg=\"http://www.pwg.org/schemas/2010/12/sm\"><pwg:Version>2.0</pwg:Version>"
                + "<scan:Platen><scan:PlatenInputCaps><scan:MaxWidth>2550</scan:MaxWidth><scan:MaxHeight>3507</scan:MaxHeight>"
                + "<scan:SettingProfiles><scan:SettingProfile><scan:ColorModes><scan:ColorMode>Grayscale8</scan:ColorMode><scan:ColorMode>RGB24</scan:ColorMode></scan:ColorModes>"
                + "<scan:DocumentFormats>" + (pdf ? "<pwg:DocumentFormat>application/pdf</pwg:DocumentFormat>" : "")
                + "<pwg:DocumentFormat>image/jpeg</pwg:DocumentFormat></scan:DocumentFormats>"
                + "<scan:SupportedResolutions><scan:DiscreteResolutions><scan:DiscreteResolution><scan:XResolution>200</scan:XResolution><scan:YResolution>200</scan:YResolution></scan:DiscreteResolution>"
                + "<scan:DiscreteResolution><scan:XResolution>300</scan:XResolution><scan:YResolution>300</scan:YResolution></scan:DiscreteResolution></scan:DiscreteResolutions></scan:SupportedResolutions>"
                + "</scan:SettingProfile></scan:SettingProfiles></scan:PlatenInputCaps></scan:Platen>"
                + "<scan:Adf><scan:AdfSimplexInputCaps><scan:SettingProfiles><scan:SettingProfile><scan:ColorModes><scan:ColorMode>RGB24</scan:ColorMode></scan:ColorModes>"
                + "</scan:SettingProfile></scan:SettingProfiles></scan:AdfSimplexInputCaps><scan:AdfDuplexInputCaps/></scan:Adf></scan:ScannerCapabilities>";
    }

    static byte[] jpeg() throws IOException {
        BufferedImage img = new BufferedImage(24, 32, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", out);
        return out.toByteArray();
    }

    private void handle(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getPath().substring("/eSCL".length());
            String method = ex.getRequestMethod();
            ex.getRequestBody().readAllBytes();
            if (path.equals("/ScannerCapabilities")) {
                send(ex, 200, "text/xml", capsXml(pdfSupported).getBytes(StandardCharsets.UTF_8));
            } else if (path.equals("/ScannerStatus")) {
                String adf = mode == Mode.JAM_AFTER_FIRST ? "ScannerAdfJam" : mode == Mode.EMPTY_FEEDER ? "ScannerAdfEmpty" : "ScannerAdfLoaded";
                send(ex, 200, "text/xml", ("<scan:ScannerStatus xmlns:scan=\"http://schemas.hp.com/imaging/escl/2011/05/03\" "
                        + "xmlns:pwg=\"http://www.pwg.org/schemas/2010/12/sm\"><pwg:State>Idle</pwg:State><scan:AdfState>" + adf
                        + "</scan:AdfState></scan:ScannerStatus>").getBytes(StandardCharsets.UTF_8));
            } else if (path.equals("/ScanJobs") && method.equals("POST")) {
                if (mode == Mode.EMPTY_FEEDER) {
                    send(ex, 503, "text/plain", new byte[0]);
                    return;
                }
                served.set(0);
                ex.getResponseHeaders().add("Location", url + "/ScanJobs/1");
                send(ex, 201, "text/plain", new byte[0]);
            } else if (path.equals("/ScanJobs/1/NextDocument")) {
                nextDocument(ex);
            } else if (path.equals("/ScanJobs/1") && method.equals("DELETE")) {
                deleted = true;
                send(ex, 200, "text/plain", new byte[0]);
            } else {
                send(ex, 404, "text/plain", new byte[0]);
            }
        } catch (IOException | RuntimeException e) {
            ex.close();
        }
    }

    private void nextDocument(HttpExchange ex) throws IOException {
        int n = served.get();
        switch (mode) {
            case SLOW -> {
                try {
                    Thread.sleep(8000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                send(ex, 404, "text/plain", new byte[0]);
            }
            case JAM_AFTER_FIRST -> {
                if (n == 0) {
                    served.incrementAndGet();
                    send(ex, 200, "image/jpeg", jpeg());
                } else {
                    send(ex, 503, "text/plain", new byte[0]);
                }
            }
            default -> {
                if (n < pageCount) {
                    served.incrementAndGet();
                    send(ex, 200, "image/jpeg", jpeg());
                } else {
                    send(ex, 404, "text/plain", new byte[0]);
                }
            }
        }
    }

    private static void send(HttpExchange ex, int status, String type, byte[] body) throws IOException {
        ex.getResponseHeaders().add("Content-Type", type);
        ex.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            ex.getResponseBody().write(body);
        }
        ex.close();
    }

    @Override
    public void close() {
        server.stop(0);
        ((java.util.concurrent.ExecutorService) server.getExecutor()).shutdownNow();
    }
}
