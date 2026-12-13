package com.oak.dms.scanintake;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Expires jobs whose lease lapsed or that no gateway ever picked up, so the UI never waits on an absent gateway. */
@Slf4j
@Component
@RequiredArgsConstructor
public class ScanMaintenance {

    private final ScanJobService jobs;
    private final ScanIntakeService intake;
    private final ScanCheckService checks;

    @Scheduled(fixedDelayString = "${dms.scanintake.sweep-interval-ms:30000}", initialDelay = 30000)
    public void sweep() {
        try {
            intake.reconcilePending();
            checks.expireStale();
            int n = jobs.expireStale();
            if (n > 0) {
                log.info("Expired {} stale scan job(s)", n);
            }
        } catch (RuntimeException e) {
            log.warn("Scan job sweep failed: {}", e.getMessage());
        }
    }
}
