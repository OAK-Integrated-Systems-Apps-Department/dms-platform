-- Pairing codes: an administrator asks for a short code on the Scanners page, types it into the gateway app on the
-- office PC, and the gateway receives its key without anyone copying one. The code is single-use and short-lived; only
-- its SHA-256 is stored. The gateway row is created when the code is redeemed, so an unused code leaves nothing behind.
CREATE TABLE scan_gateway_pairings (
    pairing_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id  UUID         NOT NULL REFERENCES tenants (tenant_id) ON DELETE CASCADE,
    code_hash  VARCHAR(64)  NOT NULL,
    label      VARCHAR(120),
    created_by UUID         NOT NULL REFERENCES users (user_id),
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ  NOT NULL,
    used_at    TIMESTAMPTZ,
    gateway_id UUID REFERENCES scan_gateways (gateway_id) ON DELETE SET NULL,
    CONSTRAINT uq_scan_gateway_pairings_code UNIQUE (code_hash)
);
CREATE INDEX ix_scan_gateway_pairings_tenant ON scan_gateway_pairings (tenant_id, created_at DESC);
