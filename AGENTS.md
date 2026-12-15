# Project Engineering Notes

This file captures repository and implementation conventions for code assistants and contributors. Keep the root README focused on the project description, user-facing features, technology stack, and installation/build instructions.

## Project and Build

- This Android application uses Kotlin, Jetpack Compose, and the Gradle wrapper. The Android application module is `apps/xingrui-manager` with Gradle path `:xingrui-manager` and package name `com.xingrui.manager`.
- The current target deployment is the Geely Xingrui E02/Flyme Auto head unit. Use JDK 17, compile SDK 35, min SDK 26, and target SDK 29. Changes to storage behavior, background services, target SDK, or on-device permission assumptions require checking compatibility with the supported head unit.
- Increase `versionCode` for every release. Keep `versionName` and its release note in sync. Preserve the installed application package name and official signing identity. Never generate or replace private signing material.
- Normal development builds use `:xingrui-manager:assembleDebug`. The project release workflow is described in `skills/xingrui-release/SKILL.md`.
- Apply Kotlin formatting conventions already used by neighboring files. Keep display strings localized consistently with the existing Chinese interface.

## Build and Release Approval

- After completing a requested change, do not build a new APK or release package automatically. Wait until the user explicitly says to build or release before running local build/package steps, GitHub Actions builds, or publishing a GitHub Release.
- A request to implement or fix a feature does not itself authorize building or publishing a new version. Keep the completed changes ready for review while waiting for build/release approval.
- While approval is pending, do not push to branches or open/update pull requests that trigger GitHub Actions builds automatically.

## Vehicle Compatibility and Permissions

- Before changing vehicle APIs, head-unit permissions, wheel input, ADB integration, storage behavior, or vehicle-specific UI, read `skills/headunit-safety/SKILL.md` and its applicable references.
- Read-only vehicle data must stay read-only. Never write to vehicle properties, CAN or MCU interfaces, firmware, system partitions, ADAS, or vehicle safety settings.
- Distinguish a requested setting from its verified runtime effect. A successful settings-provider write alone is not evidence that adbd started, the USB function changed, the host authorized the device, or a computer can communicate with the head unit.
- Determine vehicle property identifiers and areas from the captured property catalog or another source for the specific target device. Unknown, unavailable, or denied values remain unavailable. Do not substitute demo values.
- Collect steering-wheel input only in the explicitly opened foreground guide. Observe existing input passively. Never inject, replay, or globally intercept keys, and do not infer hardware ownership from an unverified event.
- A privileged or platform-signed APK only receives permissions trusted by the target device. Do not assume an installer script can grant system UID, system signature, root, or permissions the platform has not authorized.

## Implementation Practices

- Keep file changes within user-selected storage roots and use the existing safe file operations. Do not delete, move, or read dash-camera recordings.
- Keep long-running, file, process, and vehicle polling work off the main thread. Tie page-specific polling and input observation to the foreground lifecycle and stop them on exit.
- Preserve bounded timeouts and output limits for diagnostics and local transfer. Diagnostic shell commands must remain an explicit read-only allowlist.
- Preserve the project license and third-party notices when changing dependencies or distributing builds.

## Verification

Use meaningful verification for code changes. While build approval is pending, review the source and use checks that do not compile or package the application. Once the user authorizes building, run the relevant Gradle unit tests, lint, and build where the local Android SDK and dependency cache permit. If a build cannot run, report the specific missing tool or dependency rather than implying the code passed.

## Local Head-Unit Knowledgebase

- Before implementing a vehicle-specific feature, read `docs/车机开发上下文.local.md` and the applicable source evidence it links to.
- Whenever a new dump or log analysis changes a vehicle/API/permission/service/compatibility fact or diagnostic method, update the local knowledgebase in the same task. Record additions, changed facts, and removals with capture date, evidence path, and confidence; retain superseded facts as historical instead of silently overwriting them.
- Keep the knowledgebase local. Its exact path is ignored by Git; do not force-add, commit, or publish it. Do not copy personal identifiers, credentials, passwords, or raw diagnostic payloads into it.
