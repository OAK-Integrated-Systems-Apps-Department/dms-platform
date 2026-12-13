-- Manual rollback ("down") for V151__scan_gateway_builtin.sql. Outside classpath:db/migration, so Flyway never runs it.
-- The built-in gateways are removed (with their scanners, sources and jobs, by cascade) because without the column they
-- would look like ordinary office gateways whose key nobody holds.
DELETE FROM scan_gateways WHERE builtin;
DROP INDEX IF EXISTS uq_scan_gateways_builtin;
ALTER TABLE scan_gateways DROP COLUMN builtin;
