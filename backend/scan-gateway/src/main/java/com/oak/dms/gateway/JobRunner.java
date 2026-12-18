package com.oak.dms.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Runs one claimed job on one adapter: renew the lease while scanning, honour cancel, spool and upload the PDF. */
public class JobRunner {
    private static final Logger log = LoggerFactory.getLogger(JobRunner.class);

    private final DmsClient client;
    private final Spool spool;
    private final Uploader uploader;
    private final ScheduledExecutorService timer;
    private final Duration renewEvery;

    /** A multi-page job nobody adds a page to or finishes for this long is stopped, so a forgotten one frees the scanner. */
    static final Duration MULTI_PAGE_IDLE = Duration.ofMinutes(15);
    /** Pages one document may hold; matches the DMS's own limit. */
    static final int MAX_PAGES = 200;
    /** How often a waiting multi-page job asks the DMS whether the person has answered. */
    Duration waitPoll = Duration.ofMillis(1500);
    Duration multiPageIdle = MULTI_PAGE_IDLE;

    public JobRunner(DmsClient client, Spool spool, Uploader uploader, ScheduledExecutorService timer, Duration renewEvery) {
        this.client = client;
        this.spool = spool;
        this.uploader = uploader;
        this.timer = timer;
        this.renewEvery = renewEvery;
    }

    /** Lease state shared between the scanning thread and the renewal thread. */
    static final class Lease implements CancelSignal, LeaseRenewer {
        private final DmsClient client;
        private final String jobId;
        private final String token;
        volatile boolean cancelRequested;
        volatile boolean lost;
        /** What the renewals report: scanning, or awaiting (a multi-page job waiting for the next page). */
        volatile String state = "scanning";
        volatile int pages;
        /** The person's answer (next / finish), set from a status reply and taken by the multi-page loop. */
        volatile String command;

        Lease(DmsClient client, String jobId, String token) {
            this.client = client;
            this.jobId = jobId;
            this.token = token;
        }

        @Override
        public void renew() {
            if (lost) {
                return;
            }
            try {
                boolean waiting = "awaiting".equals(state);
                DmsClient.StatusReply r = client.postStatus(jobId, token, state, null, null, waiting ? pages : null);
                if (r.cancelRequested()) {
                    cancelRequested = true;
                }
                if (r.command() != null) {
                    command = r.command();
                }
            } catch (DmsClient.LeaseLostException e) {
                lost = true;
                log.warn("Lease lost for job={} ({}); stopping the scan", jobId, e.code);
            } catch (RuntimeException e) {
                log.warn("Lease renewal for job={} failed ({}); will retry", jobId, e.getMessage());
            }
        }

        @Override
        public boolean isCancelled() {
            return cancelRequested || lost;
        }
    }

    public void run(DmsClient.ClaimedJob job, ScannerAdapter adapter) {
        String jobId = job.jobId();
        Lease lease = new Lease(client, jobId, job.leaseToken());
        lease.renew(); // tells the DMS the scan has started and picks up an early cancel
        ScheduledFuture<?> renewal = timer.scheduleWithFixedDelay(lease::renew, renewEvery.toMillis(), renewEvery.toMillis(), TimeUnit.MILLISECONDS);
        ScanOutcome outcome;
        try {
            ScanSettings settings = ScanSettings.from(job.settings());
            outcome = settings.multiPage() ? scanSeveralPages(adapter, settings, lease) : adapter.scan(settings, lease, lease);
        } catch (RuntimeException e) {
            log.error("Adapter {} crashed on job={}: {}", adapter.deviceKey(), jobId, e.getClass().getSimpleName());
            outcome = ScanOutcome.failure("ADAPTER_ERROR", "The gateway could not drive the scanner.");
        } finally {
            renewal.cancel(false);
        }
        try {
            finish(job, lease, outcome);
        } finally {
            if (outcome.pdf != null) {
                try {
                    Files.deleteIfExists(outcome.pdf); // no-op once adopted by the spool
                } catch (IOException ignored) {
                    // best effort
                }
            }
        }
    }

    /**
     * A multi-page job: scan a pass, tell the DMS how many pages are held, and wait for the person to put the next page
     * on the glass ("next") or to be done ("finish"). Every pass's page images are kept here and only joined into one PDF
     * at the end, so a cancel, a failure or a timeout anywhere leaves nothing half-made to upload.
     */
    private ScanOutcome scanSeveralPages(ScannerAdapter adapter, ScanSettings settings, Lease lease) {
        if (!adapter.supportsMultiPage()) {
            return ScanOutcome.failure("UNSUPPORTED_SETTING", "This scanner cannot scan several pages into one document.");
        }
        List<Path> pages = new ArrayList<>();
        try {
            while (true) {
                lease.state = "scanning";
                ScanOutcome pass = adapter.scanPages(settings, lease, lease);
                if (!pass.isSuccess()) {
                    return pass;
                }
                pages.addAll(pass.pages);
                if (pages.size() > MAX_PAGES) {
                    return ScanOutcome.failure("TOO_MANY_PAGES", "A document can hold at most " + MAX_PAGES + " scanned pages.");
                }
                lease.pages = pages.size();
                lease.command = null;
                lease.state = "awaiting";
                String answer = waitForAnswer(lease);
                if (answer == null) {
                    return lease.isCancelled() ? ScanOutcome.cancelled()
                            : ScanOutcome.failure("IDLE_TIMEOUT", "No page was added or finished for "
                            + multiPageIdle.toMinutes() + " minutes, so the scan was stopped. Nothing was saved.");
                }
                if (answer.equals("finish")) {
                    lease.state = "scanning";
                    Path out = Files.createTempFile(pages.get(0).getParent(), "scan-", ".pdf");
                    try {
                        JpegPdfWriter.write(pages, settings.resolution(), out);
                    } catch (IOException e) {
                        Files.deleteIfExists(out);
                        return ScanOutcome.failure("UNSUPPORTED_FORMAT", "The scanned pages could not be assembled into a PDF.");
                    }
                    return ScanOutcome.success(out);
                }
            }
        } catch (IOException e) {
            return ScanOutcome.failure("ADAPTER_ERROR", "The gateway could not assemble the scanned pages.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ScanOutcome.cancelled();
        } finally {
            for (Path p : pages) {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best effort
                }
            }
        }
    }

    /** Polls the DMS (each report also renews the lease) until the person answers; null on cancel, lost lease or timeout. */
    private String waitForAnswer(Lease lease) throws InterruptedException {
        long deadline = System.nanoTime() + multiPageIdle.toNanos();
        while (!lease.isCancelled() && System.nanoTime() < deadline) {
            lease.renew();
            String answer = lease.command;
            if (answer != null) {
                lease.command = null;
                return answer;
            }
            Thread.sleep(waitPoll.toMillis());
        }
        return null;
    }

    private void finish(DmsClient.ClaimedJob job, Lease lease, ScanOutcome o) {
        String jobId = job.jobId();
        if (lease.lost) {
            log.warn("Job={} abandoned: lease lost; the scan is discarded and nothing is uploaded", jobId);
            return;
        }
        if (o.status == ScanOutcome.Status.CANCELLED || (o.isSuccess() && lease.cancelRequested)) {
            log.info("Job={} cancelled", jobId);
            report(jobId, job.leaseToken(), "cancelled", null, null);
            return;
        }
        if (!o.isSuccess()) {
            log.warn("Job={} failed code={}", jobId, o.errorCode);
            report(jobId, job.leaseToken(), "failed", o.errorCode, o.message);
            return;
        }
        Spool.Sidecar meta = new Spool.Sidecar();
        meta.kind = "job";
        meta.jobId = jobId;
        meta.leaseToken = job.leaseToken();
        meta.filename = "scan-" + jobId + ".pdf";
        try {
            Spool.Entry entry = spool.adopt(o.pdf, meta);
            entry.data.sha256 = PdfFiles.sha256(entry.pdf);
            spool.save(entry);
            uploader.attempt(entry);
        } catch (IOException e) {
            log.error("Job={} could not be spooled: {}", jobId, e.getClass().getSimpleName());
            report(jobId, job.leaseToken(), "failed", "SPOOL_ERROR", "The gateway could not store the scan.");
        }
    }

    private void report(String jobId, String lease, String status, String code, String message) {
        try {
            client.postStatus(jobId, lease, status, code, message);
        } catch (DmsClient.LeaseLostException e) {
            log.warn("Job={} status {} not accepted: {}", jobId, status, e.code);
        } catch (RuntimeException e) {
            log.warn("Job={} status {} not delivered: {}", jobId, status, e.getMessage());
        }
    }
}
