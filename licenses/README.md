# Third-party license inventory

Runtime library families are Kotlin / kotlinx.coroutines and AndroidX Activity, Core, Lifecycle, Navigation, Compose UI/Foundation/Material3. These use the Apache License 2.0; the complete license is in Apache-2.0.txt. The test-only JUnit4 license is in EPL-1.0.txt.

Canonical license sources:
- https://www.apache.org/licenses/LICENSE-2.0.txt
- https://github.com/junit-team/junit4/blob/r4.13.2/LICENSE-junit.txt
- https://android.googlesource.com/platform/frameworks/support/+/androidx-main/LICENSE.txt
- https://github.com/JetBrains/kotlin/blob/v2.0.21/license/LICENSE.txt
- https://github.com/Kotlin/kotlinx.coroutines/blob/1.9.0/LICENSE.txt

The pinned direct dependency coordinates and BOM are in app/build.gradle.kts. The resolved release runtime component inventory is recorded in runtime-dependencies.txt after verification. Build/test-only components are not included in release APKs.
