package com.oak.dms.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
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
                DmsClient.StatusReply r = client.postStatus(jobId, token, "scanning", null, null);
                if (r.cancelRequested()) {
                    cancelRequested = true;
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
            outcome = adapter.scan(ScanSettings.from(job.settings()), lease, lease);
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
