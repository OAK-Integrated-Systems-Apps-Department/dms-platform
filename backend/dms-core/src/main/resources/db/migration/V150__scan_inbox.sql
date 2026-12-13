-- The scan inbox: PDFs that arrive from a scan-to-folder source with no destination configured wait here until a person
-- chooses the folder, document type and title (and so the document is created with every normal rule applied - antivirus,
-- retention, search - at that moment, not before).
--
--   scan.inbox.file   see the inbox, download an item, file it into a folder, or discard it
--
-- Seeded like V105/V149: granted to no role; TENANT_ADMIN/PLATFORM_ADMIN hold it implicitly.

-- A source now chooses between two behaviours: both a destination folder and a document type (file straight in, as
-- before), or neither (send to the inbox).
ALTER TABLE intake_sources ALTER COLUMN destination_folder_id DROP NOT NULL;
ALTER TABLE intake_sources ALTER COLUMN document_type_id DROP NOT NULL;
ALTER TABLE intake_sources ADD CONSTRAINT ck_intake_sources_folder_and_type
    CHECK ((destination_folder_id IS NULL) = (document_type_id IS NULL));

-- One received file waiting to be filed. The PDF itself is kept in the tenant's document storage (encrypted like any
-- document) under object_key; it is deleted as soon as the item is filed or discarded.
CREATE TABLE scan_inbox_items (
    item_id             UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id           UUID         NOT NULL REFERENCES tenants (tenant_id) ON DELETE CASCADE,
    gateway_id          UUID         NOT NULL REFERENCES scan_gateways (gateway_id) ON DELETE CASCADE,
    source_id           UUID         REFERENCES intake_sources (source_id) ON DELETE SET NULL,
    source_label        VARCHAR(120) NOT NULL,
    submission_id       UUID         REFERENCES intake_submissions (submission_id) ON DELETE SET NULL,
    original_filename   VARCHAR(300) NOT NULL,
    suggested_title     VARCHAR(300) NOT NULL,
    size_bytes          BIGINT       NOT NULL,
    checksum_sha256     VARCHAR(64)  NOT NULL,
    storage_location_id UUID         NOT NULL,
    object_key          VARCHAR(500) NOT NULL,
    status              VARCHAR(10)  NOT NULL DEFAULT 'pending'
        CHECK (status IN ('pending', 'filing', 'filed', 'discarded', 'rejected')),
    claimed_at          TIMESTAMPTZ,
    received_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    resolved_at         TIMESTAMPTZ,
    resolved_by         UUID REFERENCES users (user_id),
    document_id         UUID,
    message             VARCHAR(500)
);
CREATE INDEX ix_scan_inbox_items_queue ON scan_inbox_items (tenant_id, status, received_at);

INSERT INTO permission_modules (module_code, module_name, description)
VALUES ('SCAN', 'Scanning', 'Office scanners and the gateways that drive them')
ON CONFLICT (module_code) DO NOTHING;

INSERT INTO permission_actions (module_id, action_code, action_name)
SELECT pm.module_id, v.action_code, v.action_name
FROM (VALUES
    ('FILE_INBOX', 'File Scan Inbox Items')
) AS v(action_code, action_name)
JOIN permission_modules pm ON pm.module_code = 'SCAN'
ON CONFLICT (module_id, action_code) DO NOTHING;

DO
$$
DECLARE
    n bigint;
BEGIN
    WITH inserted AS (
        INSERT INTO permissions (permission_code, name, action_id)
        SELECT v.permission_code, v.name, pa.action_id
        FROM (VALUES
            ('scan.inbox.file', 'File items from the scan inbox', 'FILE_INBOX')
        ) AS v(permission_code, name, action_code)
        JOIN permission_modules pm ON pm.module_code = 'SCAN'
        JOIN permission_actions pa ON pa.module_id = pm.module_id AND pa.action_code = v.action_code
        ON CONFLICT (permission_code) WHERE tenant_id IS NULL DO NOTHING
        RETURNING 1)
    SELECT count(*) INTO n FROM inserted;
    RAISE NOTICE 'V150: % scan inbox permission(s) seeded (granted to no role)', n;
END;
$$;
