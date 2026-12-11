-- What each gateway reports about itself on its heartbeat, so the Scanners page can say which version is running
-- and whether a newer one is available. Both are optional: gateways paired before this column existed keep working.
ALTER TABLE scan_gateways ADD COLUMN gateway_version VARCHAR(40);
ALTER TABLE scan_gateways ADD COLUMN gateway_os VARCHAR(80);
