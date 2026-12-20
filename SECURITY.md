# DHT Crawler Pro security

This page explains what DHT Crawler Pro does on the network and how it protects your catalogue, in plain terms.

## On the network

- **Ordinary DHT node.** The crawler joins the public BitTorrent DHT as an ordinary node and fetches only each torrent's description, checked against its hash before it is saved (`CrawlEngine.kt`, `Bencode.kt`).
- **Nothing about other people is kept.** Node and peer addresses are held in memory only. A fresh random node ID and peer ID are used for every run, and no client name or version is sent.
- **You decide when it runs.** The crawler is off until you switch it on, and can be limited to Wi-Fi, charging or a VPN.

## On the phone

- **The catalogue is always encrypted.** Catalogue records are encrypted with AES-256-GCM. The key is held in Android Keystore, which cannot be exported (`AppLock.kt` and the catalogue store).
- **Optional password lock.** Setting a password adds a second layer: the key is also wrapped with a key derived from your password using Argon2id, with optional fingerprint unlock.
- **Encrypted backups** use AES-256-GCM with a key derived from your passphrase.
- **Screens are hidden** from screenshots and the recent-apps preview, and Android backup is switched off.

## Permissions

Internet (the DHT), notifications, running in the background while the crawler is on, start at boot (only if you left the crawler on) and fingerprint (optional). No adverts, no trackers, no analytics, no location.

## Check the APK matches this code

Every release is checked automatically: the **Verify release** workflow builds DHT Crawler Pro from this source and compares every file inside the published APK with its own build. The only files allowed to differ are the signature files, which only the original signing key can make. You can run the same check yourself with `.github/verify_apk.py`.

## Reporting a problem

If you find a security problem, please email **hello@torusapps.com** with "DHT Crawler Pro security" in the subject, rather than opening a public issue. Reports are read by the developer, and confirmed issues are fixed and credited (with your permission) on torusapps.com.
