-- Direct scanning: a gateway that runs inside the DMS server itself, for an organisation whose server sits on the same
-- network as its scanners. At most one per organisation. Its key is never stored anywhere but the hash: the server issues
-- a fresh one each time it (re)starts the built-in gateway and hands it to the process it launches.
ALTER TABLE scan_gateways ADD COLUMN builtin BOOLEAN NOT NULL DEFAULT false;
CREATE UNIQUE INDEX uq_scan_gateways_builtin ON scan_gateways (tenant_id) WHERE builtin;
