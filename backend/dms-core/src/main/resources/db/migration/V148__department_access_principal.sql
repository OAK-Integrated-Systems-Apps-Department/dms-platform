-- Access lists (folders and documents) can name a department as well as a user or a role: everyone whose
-- profile is in that department gets the level. principal_id is not a foreign key (it names a user, a role or
-- a department), same as before.
ALTER TABLE folder_access DROP CONSTRAINT ck_folder_access_principal_type;
ALTER TABLE folder_access ADD CONSTRAINT ck_folder_access_principal_type
    CHECK (principal_type IN ('user', 'role', 'department'));
ALTER TABLE document_access DROP CONSTRAINT ck_document_access_principal_type;
ALTER TABLE document_access ADD CONSTRAINT ck_document_access_principal_type
    CHECK (principal_type IN ('user', 'role', 'department'));
ALTER TABLE folder_access ALTER COLUMN principal_type TYPE VARCHAR(12);
ALTER TABLE document_access ALTER COLUMN principal_type TYPE VARCHAR(12);

-- Moving someone to another department changes what they can open, so it ends every cached answer for the tenant
-- (the same reason a role change does).
CREATE TRIGGER trg_users_department_access_generation AFTER UPDATE ON users
    FOR EACH ROW WHEN (OLD.department_id IS DISTINCT FROM NEW.department_id)
    EXECUTE FUNCTION bump_access_generation();
