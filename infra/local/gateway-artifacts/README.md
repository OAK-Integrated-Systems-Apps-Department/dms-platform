# Gateway release files

dms-core serves these to administrators at Administration > Scanners (read-only mount, see docker-compose.yml). Put a
release here with `backend/scan-gateway/fetch-release.sh gateway-vX.Y.Z infra/local/gateway-artifacts`. Only files listed in
`gateway-manifest.json` whose SHA-256 matches are offered, and only native installers (`.msi`, `.deb`, `.rpm`, `.pkg`): a zip, tar.gz, jar or script in the manifest is ignored. Contents other than this file are git-ignored.
