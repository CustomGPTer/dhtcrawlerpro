# DHT Crawler Pro 1.0.6 security notes

## Network access

The user starts the crawler or confirms an individual availability check. DHT and peer exchanges use public UDP and TCP. Other participants can see the address used for those connections. Android reports which network is active. Its VPN indicator cannot establish how a provider handles traffic or guarantee anonymity. The VPN requirement covers DHT activity. A separate torrent client, the system file picker and external links use their own network settings.

The application checks for updates on request using HTTPS and verifies a signed catalogue. Optional language packs come from Mozilla over HTTPS with the DHTCrawler user agent. Their size and digest are checked locally. Translation is performed on the device. No analytics service is included.

## Local data

SQLCipher protects the local catalogue. Android Keystore protects its key, with hardware support depending on the phone. Setting a password adds a password-derived wrap and enables protected windows. Strong biometric unlock is optional on supported devices. An active crawler can continue indexing after the UI locks. A stopped or paused service relinquishes that access. The phone must be unlocked in the app before restarting password-protected work.

Cloud backup and automatic device transfer are excluded by the app. Encrypted backups use a separate passphrase. The exported PC database ZIP, HTML, CSV and magnet list are unencrypted. Sensitive clipboard marking can limit previews on supporting Android versions. Pasting into another application discloses the link. Removing local data does not remove external copies or guarantee physical erasure of storage cells.

## Check the APK matches this code

Every release is checked: the **Verify release** workflow builds DHT Crawler Pro from this source and compares every file inside the published APK with its own build. The only files allowed to differ are the signature files, which only the original signing key can make. You can run the same check yourself with `.github/verify_apk.py`.

## Reporting a problem

Please email **hello@torusapps.com** with "DHT Crawler Pro security" in the subject, rather than opening a public issue. Confirmed issues are fixed and credited (with your permission) on torusapps.com.

If you report a security issue to hello@torusapps.com, please omit signing material, passwords, private searches and identifying details.
