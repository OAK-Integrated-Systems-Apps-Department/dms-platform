-- Manual rollback ("down") for V150__scan_inbox.sql.
--
-- Outside classpath:db/migration, so Flyway never runs it. Drops the inbox, restores the NOT NULL columns (sources with
-- no folder/type are removed first, since they cannot exist without them), and removes the seeded permission.
-- Files still waiting in the inbox stay in document storage under scan-inbox/ and must be removed by hand.
DROP TABLE IF EXISTS scan_inbox_items;
DELETE FROM intake_sources WHERE destination_folder_id IS NULL;
ALTER TABLE intake_sources DROP CONSTRAINT IF EXISTS ck_intake_sources_folder_and_type;
ALTER TABLE intake_sources ALTER COLUMN destination_folder_id SET NOT NULL;
ALTER TABLE intake_sources ALTER COLUMN document_type_id SET NOT NULL;
DELETE FROM role_permissions
WHERE permission_id IN (SELECT permission_id FROM permissions WHERE permission_code = 'scan.inbox.file' AND tenant_id IS NULL);
DELETE FROM permissions WHERE permission_code = 'scan.inbox.file' AND tenant_id IS NULL;
DELETE FROM permission_actions
WHERE action_code = 'FILE_INBOX'
  AND module_id = (SELECT module_id FROM permission_modules WHERE module_code = 'SCAN');
