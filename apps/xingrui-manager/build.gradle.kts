plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.xingrui.manager"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.xingrui.manager"
        minSdk = 26
        // Retain the verified head-unit storage behavior during this UI migration.
        // Raising targetSdk requires a separate scoped-storage/foreground-service migration.
        targetSdk = 29
        versionCode = 41
        versionName = "1.0.41-beta"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    testOptions { unitTests.isReturnDefaultValues = true }
    lint {
        // This distribution targets a vendor Android head unit, not Google Play.
        disable += setOf("ExpiredTargetSdkVersion", "OldTargetApi", "QueryAllPackagesPermission")
    }
}

// Make corresponding source available to LAN users even when origin is private.
val correspondingSource by tasks.registering(Zip::class) {
    mustRunAfter(rootProject.tasks.named("wrapper"))
    archiveFileName.set("source.zip")
    destinationDirectory.set(layout.buildDirectory.dir("generated/corresponding-source/res/raw"))
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    from(rootProject.projectDir) {
        include("LICENSE", "NOTICE", "README.md", "build.gradle.kts", "settings.gradle.kts", "gradle.properties", "gradlew", "gradlew.bat")
        include("gradle/wrapper/**", "apps/xingrui-manager/build.gradle.kts", "apps/xingrui-manager/proguard-rules.pro", "apps/xingrui-manager/src/**", "tools/**", "skills/**", "docs/**", "licenses/**", ".github/**", ".gitignore")
        exclude("**/build/**", "**/.tmp/**", "**/__pycache__/**", "**/*.jks", "**/*.keystore", "**/*.pk8", "**/*.pem", "**/source.zip")
        exclude("docs/会话上下文*", "docs/车机操作记录.md", "docs/车机信息.md", "docs/车机开发上下文.local.md", "tools/patch_*.py", "tools/build_demo.py")
    }
}
android.sourceSets.getByName("main").res.srcDir(layout.buildDirectory.dir("generated/corresponding-source/res"))
tasks.named("preBuild").configure { dependsOn(correspondingSource) }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
