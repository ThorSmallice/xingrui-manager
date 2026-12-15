---
name: xingrui-release
description: Build, sign, and publish XingRui Manager GitHub Releases for future version updates.
---

# XingRui Manager releases

Use this project workflow whenever XingRui Manager is updated for distribution.

Start this workflow only after the user explicitly authorizes building or releasing. Completing a feature or fix alone is not approval to run local builds, GitHub Actions builds, or publish a GitHub Release. If the user pauses or withdraws approval, stop build/release work and wait for renewed approval.

While approval is pending, do not push to branches or open/update pull requests that trigger GitHub Actions builds automatically.

1. Increase `versionCode` and update `versionName` in `apps/xingrui-manager/build.gradle.kts`. Never reuse a version code.
2. Add `docs/RELEASE-<versionName>.md` with user-visible changes and installation / compatibility notes. Update the current version and feature summary in `README.md`.
3. Preserve `applicationId` (`com.xingrui.manager`) and the established official beta platform signing identity (SHA-256 `c8a2e9bccf597c2fb6dc66bee293fc13f2fc47ec77bc6b2b0d52c11f51192ab8`). Never create a replacement key or commit signing material. The installer rejects updates whose signer differs from the installed app.
4. Build locally with `python tools/build.py --platform-only` for the installable official beta package; this runs the project checks and writes a platform-signed APK, source, metadata, checksums, and a versioned ZIP under `dist/`. The normal build variant is signed with a separate keystore and cannot update platform-signed installations.
5. Commit and push the source and release note. Pushing the matching `xingrui-v<versionName>` tag starts `XingRui Manager GitHub Release`; manual dispatch remains available. The workflow runs the Android verification tasks, signs the APK with repository Actions secrets, and creates or updates a prerelease for `-beta` versions. It attaches a version-named APK and the complete release ZIP.
6. Required repository secrets: `XR_PLATFORM_KEY_BASE64` (base64 of the matching `platform.pk8`) and `XR_PLATFORM_CERT_BASE64` (base64 of its `platform.x509.pem`). Both must match the official beta signing identity above. Do not print or check in secrets.
7. Before publishing a tag, ensure the regular Android CI workflow passed for that commit. Release workflow deliberately skips duplicate tests and builds the signed release artifact only.

Online update links must use the public asset URL form:
`https://github.com/<owner>/<repo>/releases/download/<tag>/<apk-name>.apk`.
The installed app validates HTTPS/GitHub host, package name, increasing version, and matching signing certificate before starting Android's installer.
