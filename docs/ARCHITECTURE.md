# Architecture and migration

`apps/xingrui-manager/src/main` is the only application source root. All active application code is Kotlin; Compose screens do not wrap legacy View pages.

The application entry initializes platform-reported user storage roots. Navigation Compose hosts five routes. Each screen owns an AndroidViewModel and exposes immutable UI state through StateFlow. The UI observes lifecycle-aware state. APK scans, file operations, diagnostics and transfer work execute outside the main thread. Configuration changes retain ViewModel state; `LifecycleStartEffect` gates vehicle polling to a visible dashboard.

The low-level services remain Android adapters with testable pure components:

- `UserStoragePolicy` and `FileOps`: canonical path confinement, no links, protected roots / recorder data, atomic outputs, checked copy/move/delete.
- `ApkValidation` / `InstallSessionLifecycle`: complete certificate-set comparison, explicit version policy, staged bytes, rollback snapshot, correct commit-before-close ordering.
- `CarValueParser` / `CarReadingConversions` / `PollingSessionGate`: strict value/status parsing, explicit standard units, NaN missing data, generation-safe stop/start.
- `TransferProtocol` / `TransferStore` / `TransferEngine`: bounded HTTP/UDP handling, confined shared paths, metadata persistence, transactional upload, restartable sessions, SSE / Range.
- `DiagnosticCommands`: exact read-only argv allowlist, bounded output/timeouts; Collector packages human-readable evidence without changing vehicle configuration.

CarData, diagnostics and system permissions still depend on the vendor OS and require separate target-device verification. CompileSdk is 35 while targetSdk intentionally stays 29 for existing head-unit external storage behavior. Updating the target API is a separate storage / foreground-service task.

The old direct aapt2+javac build is retired. Gradle resolves Kotlin / Compose and generates `source.zip` from an allowlist before resource merging. The LAN service offers that exact source archive and license; private signing keys, logs, browser sessions, SDKs and historical device dumps are excluded. Releases are signed outside source control with existing local identities and include checksums.
