-- Adding scanners by hand: a manual flag on scanners, and the permission that lets someone other than a tenant
-- administrator manage them.
--
--   scan.scanners.manage   add, rename, re-address, switch on/off and remove scanners
--
-- Seeded like V105: granted to no role; TENANT_ADMIN/PLATFORM_ADMIN hold it implicitly, and a tenant admin grants it
-- to other roles at runtime.

-- A manually added scanner keeps the name it was given when its gateway reports it (a heartbeat still refreshes its
-- capabilities and last-seen time).
ALTER TABLE scanners ADD COLUMN manual BOOLEAN NOT NULL DEFAULT false;

INSERT INTO permission_modules (module_code, module_name, description)
VALUES ('SCAN', 'Scanning', 'Office scanners and the gateways that drive them')
ON CONFLICT (module_code) DO NOTHING;

INSERT INTO permission_actions (module_id, action_code, action_name)
SELECT pm.module_id, v.action_code, v.action_name
FROM (VALUES
    ('MANAGE_SCANNERS', 'Manage Scanners')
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
            ('scan.scanners.manage', 'Manage scanners', 'MANAGE_SCANNERS')
        ) AS v(permission_code, name, action_code)
        JOIN permission_modules pm ON pm.module_code = 'SCAN'
        JOIN permission_actions pa ON pa.module_id = pm.module_id AND pa.action_code = v.action_code
        ON CONFLICT (permission_code) WHERE tenant_id IS NULL DO NOTHING
        RETURNING 1)
    SELECT count(*) INTO n FROM inserted;
    RAISE NOTICE 'V149: % scanner permission(s) seeded (granted to no role)', n;
END;
$$;
