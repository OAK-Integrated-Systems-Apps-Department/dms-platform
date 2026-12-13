-- Manual rollback ("down") for V154__scan_gateway_version.sql. Outside classpath:db/migration, so Flyway never runs it.
ALTER TABLE scan_gateways DROP COLUMN IF EXISTS gateway_os;
ALTER TABLE scan_gateways DROP COLUMN IF EXISTS gateway_version;
