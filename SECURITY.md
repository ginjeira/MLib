# Security policy

MLib is a personal project currently distributed as evaluation releases. Only the latest published release is supported.

## Reporting a vulnerability

Do not open a public issue for a vulnerability. Use GitHub's private vulnerability reporting on this repository (Security -> Report a vulnerability) so the report and any proof of concept remain private until a fix is available.

Include:

- affected version and platform (Android ABI or desktop OS);
- the affected component (for example Telegram sign-in, CloudSync, update verification or audio import);
- reproduction steps or a minimal proof of concept;
- whether the issue requires a malicious local app, a Telegram account, physical access or a compromised remote service.

Never include real Telegram API hashes, session data, recovery codes, signing keys or user media in a report.

## Release integrity

Android releases are signed with the MLib release key. Publication is manual: a `v*` tag push does not publish. A maintainer dispatches the release workflow with an existing tag, the read-only build job builds and verifies the APKs, and the separate publish job requires approval on the protected `release` environment before it signs and publishes. If the build or publish job fails before a release is created, a guarded cleanup job deletes the tag. The workflow fails if the APK signer certificate SHA-256 does not match the expected MLib fingerprint. Published assets are immutable: the workflow never overwrites an existing release, so a correction requires a new tag. Each release publishes SHA-256 checksums, an SPDX SBOM and a build-provenance attestation; users should verify the checksums before installing.

Desktop update packaging is disabled. Desktop update verification fails closed until an MLib signing key is provisioned.

## Out of scope

- Vulnerabilities in Telegram itself, TDLib, Android, the operating system or third-party music bots.
- Reports requiring a rooted device, a compromised OS, a compromised GitHub account or the MLib signing key.
- Terms-of-service or copyright disputes; those are product/legal issues, not software vulnerabilities.
