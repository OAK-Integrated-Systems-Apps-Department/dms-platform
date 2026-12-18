-- Multi-page scan jobs (flatbed scanners take one sheet at a time).
--
-- A job started with the setting multiPage=true does not finish after one pass: the gateway scans a page, reports
-- 'awaiting' with how many pages it holds, and waits while the person puts the next page on the glass. The person's
-- choice ("scan next page" / "finish") is stored in pending_command until the gateway's next status report collects it.
-- While awaiting, the job still holds its scanner (the partial unique index), so nobody else's scan can start mid-document.

ALTER TABLE scan_jobs DROP CONSTRAINT scan_jobs_status_check;
ALTER TABLE scan_jobs ADD CONSTRAINT scan_jobs_status_check
    CHECK (status IN ('queued', 'claimed', 'scanning', 'awaiting', 'uploading', 'completed', 'failed', 'cancelled', 'expired'));

DROP INDEX uq_scan_jobs_one_active_per_scanner;
CREATE UNIQUE INDEX uq_scan_jobs_one_active_per_scanner ON scan_jobs (scanner_id)
    WHERE status IN ('claimed', 'scanning', 'awaiting', 'uploading');

ALTER TABLE scan_jobs
    ADD COLUMN page_count      INTEGER     NOT NULL DEFAULT 0,
    ADD COLUMN pending_command VARCHAR(10) CHECK (pending_command IN ('next', 'finish'));
