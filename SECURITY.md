# DHT Crawler Pro 1.0.7 security notes

## Network access

The user starts the crawler or confirms an individual availability check. DHT and peer exchanges use public UDP and TCP. Other participants can see the address used for those connections. Android reports which network is active. Its VPN indicator cannot establish how a provider handles traffic or guarantee anonymity. The VPN requirement covers DHT activity. A separate torrent client, the system file picker and external links use their own network settings.

The application checks for updates on request using HTTPS and verifies a signed catalogue. Optional language packs come from Mozilla over HTTPS with the DHTCrawler user agent. Their size and digest are checked locally. Translation is performed on the device. No analytics service is included.

## Local data

SQLCipher protects the local catalogue. Android Keystore protects its key, with hardware support depending on the phone. Setting a password adds a password-derived wrap and enables protected windows. Strong biometric unlock is optional on supported devices. With a password set, the crawler can keep working while the app is locked without holding the catalogue key. Within about a second of the app locking, the crawler releases the key and writes new finds to a separate holding store. Each batch is encrypted in memory with a fresh AES-256-GCM key, which is itself encrypted to an RSA-3072 OAEP (SHA-256) public key, before anything is written. The matching private key is stored encrypted with a key derived from the catalogue key and sealed with Android Keystore, so batches cannot be read until the catalogue is unlocked. Batch sizes are padded to 16 KB steps. Duplicate checks against the catalogue and blocked keywords are applied when batches are merged after unlocking; adult filtering and private-torrent exclusion apply before storage. Altered or unreadable batches are deleted without being used. The holding store is limited to 256 MB and 4,000 batches, is removed by Clear, Remove crawled entries and a full erase, and is excluded from backups and device transfer. Recent finds exist in app memory for a few seconds before encryption, as they always have. Keys for the holding store are created at the first unlock after installing this version; until then a locked crawler waits as before. Locked crawling can be switched off in crawler settings.

Cloud backup and automatic device transfer are excluded by the app. Encrypted backups use a separate passphrase. The exported PC database ZIP, HTML, CSV and magnet list are unencrypted. Sensitive clipboard marking can limit previews on supporting Android versions. Pasting into another application discloses the link. Removing local data does not remove external copies or guarantee physical erasure of storage cells.

If you report a security issue to hello@torusapps.com, please omit signing material, passwords, private searches and identifying details.
