-- Manual rollback ("down") for V153__scan_checks_and_direct_ranges.sql. Outside classpath:db/migration, so Flyway never runs it.
DROP TABLE IF EXISTS scan_direct_ranges;
DROP TABLE IF EXISTS scan_checks;
