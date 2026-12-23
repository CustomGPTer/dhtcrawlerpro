# DHT Crawler Pro 1.0.8 security notes

## Network access

The user starts the crawler or confirms an individual availability check. DHT and peer exchanges use public UDP and TCP. Other participants can see the address used for those connections. Android reports which network is active. Its VPN indicator cannot establish how a provider handles traffic or guarantee anonymity. The VPN requirement covers DHT activity. A separate torrent client, the system file picker and external links use their own network settings.

The application checks for updates on request using HTTPS and verifies a signed catalogue. Optional language packs come from Mozilla over HTTPS with the DHTCrawler user agent. Their size and digest are checked locally. Translation is performed on the device. No analytics service is included.

## Local data

From 1.0.8 the catalogue and search settings are not encrypted by the app, for speed. They are kept in the app's private storage, which Android does not let other apps read, and are covered by the phone's own file-based storage encryption when the phone is locked after a restart. Someone with root access, or with forensic access to an unlocked phone, could read them. The optional password locks the app: it is checked with Argon2id (64 MB, 3 passes) against a key sealed with Android Keystore, wrong guesses wait longer each time, an opt-in setting erases the catalogue after 10 wrong passwords, screens are hidden from screenshots and the recents view, and strong biometric unlock is optional. The crawler keeps working while the app is locked and needs no key. Updating from 1.0.7 converts the encrypted catalogue to a plain one at the first unlock and removes the old encrypted file and holding store.

Cloud backup and automatic device transfer are excluded by the app. Encrypted backups use a separate passphrase. The exported PC database ZIP, HTML, CSV and magnet list are unencrypted. Sensitive clipboard marking can limit previews on supporting Android versions. Pasting into another application discloses the link. Removing local data does not remove external copies or guarantee physical erasure of storage cells.

If you report a security issue to hello@torusapps.com, please omit signing material, passwords, private searches and identifying details.
