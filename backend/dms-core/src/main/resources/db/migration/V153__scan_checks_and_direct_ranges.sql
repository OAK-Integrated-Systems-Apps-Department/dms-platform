-- Scanner connection checks and test scans (run by the scanner's gateway, requested from the Scanners page), and the
-- network ranges a platform administrator has approved for direct scanning from the DMS server.

-- A check is either 'connection' (the gateway asks the scanner for its capabilities: "connection verified") or 'test_scan'
-- (it scans one page and throws it away: "test scan succeeded"). Never a document. One open check per scanner.
CREATE TABLE scan_checks (
    check_id     UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id    UUID         NOT NULL REFERENCES tenants (tenant_id) ON DELETE CASCADE,
    scanner_id   UUID         NOT NULL REFERENCES scanners (scanner_id) ON DELETE CASCADE,
    gateway_id   UUID         NOT NULL REFERENCES scan_gateways (gateway_id) ON DELETE CASCADE,
    kind         VARCHAR(12)  NOT NULL CHECK (kind IN ('connection', 'test_scan')),
    state        VARCHAR(8)   NOT NULL CHECK (state IN ('pending', 'running', 'passed', 'failed')),
    error_code   VARCHAR(40),
    message      VARCHAR(500),
    requested_by UUID         NOT NULL REFERENCES users (user_id),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    claimed_at   TIMESTAMPTZ,
    completed_at TIMESTAMPTZ
);
CREATE INDEX ix_scan_checks_gateway_pending ON scan_checks (gateway_id, created_at) WHERE state = 'pending';
CREATE INDEX ix_scan_checks_scanner ON scan_checks (scanner_id, created_at DESC);
CREATE UNIQUE INDEX uq_scan_checks_one_open_per_scanner ON scan_checks (scanner_id) WHERE state IN ('pending', 'running');

-- Direct scanning (the DMS server talks to the scanner itself) is allowed only for targets inside BOTH the deployment's
-- approved ranges (configuration) and the ranges a platform administrator granted this organisation here, per site.
CREATE TABLE scan_direct_ranges (
    range_id   UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id  UUID         NOT NULL REFERENCES tenants (tenant_id) ON DELETE CASCADE,
    site_label VARCHAR(120),
    cidr       VARCHAR(18)  NOT NULL,
    created_by UUID,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_scan_direct_ranges UNIQUE (tenant_id, cidr)
);
