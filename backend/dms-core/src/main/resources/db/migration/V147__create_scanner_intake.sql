-- Scanner integration: office gateways, the scanners they expose, watched-folder intake sources,
-- interactive scan jobs, and the idempotent submission ledger.
-- Design: docs/DMS-Scanner-Integration-Guide.md.
--
-- Nothing is granted to a role here: gateway/source/scanner administration is tenant-administrator only
-- (@authz.isTenantAdmin()), and starting a scan needs docm.documents.create plus edit access to the folder,
-- exactly like an ordinary upload.

-- A gateway is an always-on office machine that polls DMS over outbound HTTPS. It authenticates with its own
-- revocable credential; only the SHA-256 of the secret is stored, so a database leak yields no working key.
CREATE TABLE scan_gateways (
    gateway_id        UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id         UUID         NOT NULL REFERENCES tenants (tenant_id) ON DELETE CASCADE,
    label             VARCHAR(120) NOT NULL,
    site_label        VARCHAR(120),
    enabled           BOOLEAN      NOT NULL DEFAULT true,
    credential_hash   VARCHAR(64)  NOT NULL,
    credential_prefix VARCHAR(12)  NOT NULL,
    last_heartbeat_at TIMESTAMPTZ,
    created_by        UUID         NOT NULL REFERENCES users (user_id),
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_scan_gateways_credential UNIQUE (credential_hash),
    CONSTRAINT uq_scan_gateways_label UNIQUE (tenant_id, label)
);

-- A physical scanner a gateway can drive. device_key identifies the PHYSICAL device (e.g. a USB serial or the
-- eSCL UUID), so one device that shows up through two drivers is still one row - and so one active scan.
CREATE TABLE scanners (
    scanner_id    UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id     UUID         NOT NULL REFERENCES tenants (tenant_id) ON DELETE CASCADE,
    gateway_id    UUID         NOT NULL REFERENCES scan_gateways (gateway_id) ON DELETE CASCADE,
    label         VARCHAR(120) NOT NULL,
    adapter_type  VARCHAR(10)  NOT NULL CHECK (adapter_type IN ('escl', 'wia', 'twain', 'sane')),
    device_key    VARCHAR(200) NOT NULL,
    device_ref    VARCHAR(500) NOT NULL,
    capabilities  TEXT         NOT NULL DEFAULT '{}',
    enabled       BOOLEAN      NOT NULL DEFAULT true,
    last_seen_at  TIMESTAMPTZ,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_scanners_device UNIQUE (tenant_id, device_key)
);
CREATE INDEX ix_scanners_gateway ON scanners (gateway_id);

-- A watched folder on a gateway, mapped to ONE DMS folder and a document type. Documents arrive under run_as_user_id
-- (an administrator, re-checked as active on every submission); with open_to_folder they are then visible to everyone
-- who can reach the destination folder, instead of private to that user.
CREATE TABLE intake_sources (
    source_id             UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id             UUID         NOT NULL REFERENCES tenants (tenant_id) ON DELETE CASCADE,
    gateway_id            UUID         NOT NULL REFERENCES scan_gateways (gateway_id) ON DELETE CASCADE,
    label                 VARCHAR(120) NOT NULL,
    source_type           VARCHAR(20)  NOT NULL CHECK (source_type IN ('scanner_panel', 'vendor_export')),
    destination_folder_id UUID         NOT NULL REFERENCES folders (folder_id),
    document_type_id      UUID         NOT NULL,
    title_template        VARCHAR(200) NOT NULL DEFAULT '{filename}',
    open_to_folder        BOOLEAN      NOT NULL DEFAULT true,
    run_as_user_id        UUID         NOT NULL REFERENCES users (user_id),
    enabled               BOOLEAN      NOT NULL DEFAULT true,
    created_by            UUID         NOT NULL REFERENCES users (user_id),
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_intake_sources_label UNIQUE (gateway_id, label)
);

-- Interactive scan jobs, started from the web UI.
CREATE TABLE scan_jobs (
    job_id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id         UUID         NOT NULL REFERENCES tenants (tenant_id) ON DELETE CASCADE,
    gateway_id        UUID         NOT NULL REFERENCES scan_gateways (gateway_id),
    scanner_id        UUID         NOT NULL REFERENCES scanners (scanner_id),
    requester_id      UUID         NOT NULL REFERENCES users (user_id),
    folder_id         UUID         NOT NULL REFERENCES folders (folder_id),
    document_type_id  UUID         NOT NULL,
    title             VARCHAR(300) NOT NULL,
    settings          TEXT         NOT NULL DEFAULT '{}',
    status            VARCHAR(12)  NOT NULL DEFAULT 'queued'
        CHECK (status IN ('queued', 'claimed', 'scanning', 'uploading', 'completed', 'failed', 'cancelled', 'expired')),
    cancel_requested  BOOLEAN      NOT NULL DEFAULT false,
    lease_token_hash  VARCHAR(64),
    lease_expires_at  TIMESTAMPTZ,
    scan_result_id    UUID,
    document_id       UUID,
    error_code        VARCHAR(60),
    error_message     VARCHAR(500),
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    completed_at      TIMESTAMPTZ
);
-- One active scan per physical device: a second claim on the same scanner violates this and is refused.
CREATE UNIQUE INDEX uq_scan_jobs_one_active_per_scanner ON scan_jobs (scanner_id)
    WHERE status IN ('claimed', 'scanning', 'uploading');
CREATE INDEX ix_scan_jobs_queue ON scan_jobs (gateway_id, status, created_at);
CREATE INDEX ix_scan_jobs_requester ON scan_jobs (tenant_id, requester_id, created_at DESC);

-- The submission ledger. A retry carries the same submission_key; the first request reserves the row (unique), is bound
-- to its content checksum, and every replay returns the original result. scope_key is 'job:<id>' or 'source:<id>'.
CREATE TABLE intake_submissions (
    submission_id    UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id        UUID         NOT NULL REFERENCES tenants (tenant_id) ON DELETE CASCADE,
    gateway_id       UUID         NOT NULL REFERENCES scan_gateways (gateway_id) ON DELETE CASCADE,
    scope_key        VARCHAR(80)  NOT NULL,
    submission_key   VARCHAR(100) NOT NULL,
    checksum_sha256  VARCHAR(64)  NOT NULL,
    original_filename VARCHAR(300),
    state            VARCHAR(10)  NOT NULL DEFAULT 'received' CHECK (state IN ('received', 'accepted', 'rejected')),
    scan_result_id   UUID,
    document_id      UUID,
    open_to_folder   BOOLEAN      NOT NULL DEFAULT false,
    error_message    VARCHAR(500),
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_intake_submissions_key UNIQUE (gateway_id, scope_key, submission_key)
);
