# DHT Crawler Pro 1.0.8

Developed by Jonathan Jackson © 2026 · [torusapps.com](https://torusapps.com/dhtcrawlerpro/)

Revision 8, version code 9, application ID `uk.jj.dhtcrawlerpro`. Android 10 and later. The Java/Kotlin namespace remains `uk.jj.dhtcrawler`. The package and release certificate must remain unchanged for an in-place update.

## Building the app

Use JDK 17 or 21, Android SDK platform 36 and build tools 35.0.0. Set ANDROID_HOME or configure the SDK in Android Studio. The wrapper downloads Gradle 8.14.3. The project uses Android Gradle Plugin 8.11.1 and Kotlin 2.2.0. A fresh build needs access to the Gradle, Google and Maven Central repositories.

From the directory containing gradlew, run `./gradlew assembleRelease`. On Windows use `gradlew.bat assembleRelease`. Without a private keystore configuration the release is unsigned. The APK is in app/build/outputs/apk/release. The original release key is stored separately. Keep it and the passwords private. A password-free template is included for local signing. Copy it to keystore.properties and supply the correct file path, alias and passwords from the private handover. The project specifies v2-only signing for this release. Confirm the previous release with `apksigner verify -v --print-certs` before signing and compare all schemes and the certificate SHA-256 after signing.

The ARM64 translation engine is prebuilt. Its JNI source and rebuild script are in native/. The build script pins the Mozilla inference source and documents its separate NDK requirements. SQLCipher libraries cover arm64-v8a, armeabi-v7a and x86_64. Offline title translation is restricted to the supported ARM64 devices. Android resources and the independent offline database viewer are under app/src/main.

## Behaviour and upgrade notes

* DHT requests and peer exchanges are public. Switch on the VPN requirement to block both crawling and manual lookups without a suitable VPN. Network transport, metering and charging are separate decisions. An unknown VPN underlay cannot satisfy Wi-Fi only. The daily traffic counter is an estimate for cellular, metered and unidentified crawler routes. It excludes DNS, network overhead, external clients and one-off checks.
* Private torrents have no public DHT checks or magnet links. Older file imports with no privacy flag are restricted. Reimport the original .torrent to verify. A magnet alone cannot prove an item's private status. Public trackers are optional. Hand private torrents to a trusted client using the original file.
* From 1.0.8 the catalogue (index.db) is a plain SQLite file in the app's private storage, protected by Android's app sandbox and the phone's own storage encryption. The optional password locks the app's screens and is still checked with Argon2id; it no longer encrypts the catalogue. The crawler saves straight into the catalogue whether the app is open, closed or locked.
* Updating from 1.0.7 or earlier: at the first unlock (or the first launch without a password) the encrypted catalogue.db is copied to index.db with sqlcipher_export, checked row for row and then removed. Anything left in 1.0.7's encrypted holding store (crawl-inbox) is merged with the usual filters and the store and its keys are removed. Until then the crawler waits. Free space of about the catalogue's size is needed for the conversion.
* Search settings kept encrypted by 1.0.7 are converted back to plain private settings at the first unlock. Full clear stops the crawler and removes the index, favourites, searches, history and keyword filters. It preserves the existing lock and other preferences. A confirmed reset also removes the local key and lock. Files exported elsewhere survive both operations.
* Schema 6 preserves file counts, last lookup attempts, privacy flags and alert progress. Filtering sees the complete new torrent file list before a 250,000-character whole-filename storage limit. Older truncated lists cannot be reconstructed. The results card and details distinguish a partial list. CSV includes all retained names. HTML previews up to 2,000 characters per entry. The PC ZIP includes an offline viewer with full stored-name search.
* New encrypted backups support up to 2,000,000 entries. Keep enough free space for an encrypted temporary file and for a database transaction when restoring. Check the preview before merging. Existing rows keep their data and can gain stronger privacy restrictions. Restoring settings stops crawling. Saved searches use a new alert baseline on the destination. Credentials, persistent start permission and external files do not transfer. Legacy encrypted backups remain readable, with only the data they originally contained.

## Tests and licensing

The tests directory contains standalone JVM regression programs. Use the release classes, Kotlin runtime, Android compile stubs and SQLite JDBC 3.49.1.0 for the SQL tests. The network fixtures use local simulated peers. InboxTest.java covers the holding store's encryption. tests/inbox-store holds a storage test that runs the real key and holding store code against small test stand-ins for Android's Context and Intent placed ahead of the Android stubs on the classpath, with the SQLCipher and AndroidX SQLite classes added. BackupStreamingTest.kt needs about 170 MB of temporary disk space. Its embedded old-format data and passphrase are synthetic.

GPL-3.0-only with the terms in NOTICE and LICENSE. The app includes the Kotlin standard library and AndroidX SQLite (Apache 2.0), SQLCipher Community 4.17.0 (Zetetic BSD-style licence) and sql.js (MIT, see app/src/main/assets/sqljs/LICENSE.txt). The native translation code and its dependencies retain their own licences. See native/build-native.sh for the pinned source and build.
