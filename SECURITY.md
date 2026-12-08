# Security Policy — BroCode Linux

## Supported Versions
Security fixes are provided for the latest release on the `main` branch.

## Security Architecture
- **Localhost-only bridge:** `BroCodeLinuxService` binds strictly to `127.0.0.1:14321` and rejects cross-origin (`Origin` / `Sec-Fetch-*`) and non-loopback `Host` requests.
- **Verified rootfs bootstrap:** Ubuntu 24.04.5 LTS ARM64 base archives are verified against a pinned SHA-256 checksum prior to extraction.
- **Backup exclusion:** `android:allowBackup="false"` plus Android 12+ `data_extraction_rules.xml` exclude `brocu_prefs.xml` and container files from cloud and device-to-device backups.

## Reporting a Vulnerability
Please report suspected security vulnerabilities privately using GitHub Security Advisories:
https://github.com/localhost-server/brocode-linux/security/advisories/new

Please include reproduction steps, affected component/version, and impact. Do not publish exploits publicly before a fix is available.
