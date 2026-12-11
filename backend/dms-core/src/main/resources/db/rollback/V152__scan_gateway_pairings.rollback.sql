-- Manual rollback ("down") for V152__scan_gateway_pairings.sql. Outside classpath:db/migration, so Flyway never runs it.
DROP TABLE IF EXISTS scan_gateway_pairings;
