// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
import java.util.Properties
plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "uk.jj.dhtcrawler"
    compileSdk = 36
    buildToolsVersion = "35.0.0"
    defaultConfig { applicationId = "uk.jj.dhtcrawlerpro"; minSdk = 29; targetSdk = 35; versionCode = 7; versionName = "1.0.6"; ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") } }
    signingConfigs { create("release") { val ks = Properties().apply { rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }; if (ks.getProperty("storeFile") != null) { storeFile = rootProject.file(ks.getProperty("storeFile")); storePassword = ks.getProperty("storePassword"); keyAlias = ks.getProperty("keyAlias"); keyPassword = ks.getProperty("keyPassword"); enableV1Signing = false; enableV2Signing = true; enableV3Signing = false; enableV4Signing = false } } }
    buildTypes { release { signingConfig = signingConfigs.getByName("release").takeIf { it.storeFile != null }; isMinifyEnabled = false } }
    packaging { jniLibs { useLegacyPackaging = true } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies { implementation("net.zetetic:sqlcipher-android:4.17.0@aar"); implementation("androidx.sqlite:sqlite-android:2.6.2") }
// The published APK is compiled under this module name. Setting it here makes a build from this source match the release exactly.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile>().configureEach { compilerOptions { moduleName.set("main") } }
