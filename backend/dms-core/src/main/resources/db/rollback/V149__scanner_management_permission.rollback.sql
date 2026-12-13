-- Manual rollback ("down") for V149__scanner_management_permission.sql.
--
-- Outside classpath:db/migration, so Flyway never runs it. Removes any role grants of the seeded code first, then the
-- permission, the action and the SCAN module, then the scanners.manual column.
DELETE FROM role_permissions
WHERE permission_id IN (SELECT permission_id FROM permissions
                        WHERE permission_code = 'scan.scanners.manage' AND tenant_id IS NULL);
DELETE FROM permissions WHERE permission_code = 'scan.scanners.manage' AND tenant_id IS NULL;
DELETE FROM permission_actions
WHERE action_code = 'MANAGE_SCANNERS'
  AND module_id = (SELECT module_id FROM permission_modules WHERE module_code = 'SCAN');
DELETE FROM permission_modules WHERE module_code = 'SCAN';
ALTER TABLE scanners DROP COLUMN manual;
