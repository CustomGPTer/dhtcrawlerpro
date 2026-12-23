<p align="center"><img src="screens/dhtcrawlerpro-icon.svg" width="96" height="96" alt="DHT Crawler Pro icon"></p>

<h1 align="center">DHT Crawler Pro</h1>

<p align="center"><b>DHT Crawler with Ultra speed and an encrypted catalogue.</b><br>A free Android app. No adverts, no tracking.</p>

<p align="center"><a href="https://torusapps.com/dhtcrawlerpro/"><b>Download DHT Crawler Pro APK</b></a> &nbsp;·&nbsp; <a href="https://torusapps.com/apps/">All Torus apps</a> &nbsp;·&nbsp; <a href="https://torusapps.com/dhtcrawlerpro/privacy/">Privacy policy</a></p>

<p align="center"><img src="screens/dhtcrawlerpro-1.webp" width="220" alt="DHT Crawler Pro screen 1"> <img src="screens/dhtcrawlerpro-2.webp" width="220" alt="DHT Crawler Pro screen 2"> <img src="screens/dhtcrawlerpro-3.webp" width="220" alt="DHT Crawler Pro screen 3"></p>

## Open source

DHT Crawler Pro is free and open source under the [GNU GPL version 3](LICENSE), with the additional terms in [NOTICE](NOTICE). Anyone can read the code, check what it does and build it themselves.

- **Source code:** the [`DHTCrawlerPro/`](DHTCrawlerPro/) folder.
- **How it is secured:** [SECURITY.md](SECURITY.md) explains what it protects against and how.
- **Every release is checked:** the [Verify release](../../actions/workflows/verify.yml) workflow builds DHT Crawler Pro from this code and confirms the published APK matches it file for file (apart from its signature).
- **Forks are welcome,** but they must keep the credit "Based on DHT Crawler Pro by Jonathan Jackson – torusapps.com" in their About screen, use their own name and icon, and stay under GPL-3.0.
- **Questions and ideas:** [Torus Apps community](https://github.com/CustomGPTer/torus-community/discussions).

### Build it yourself

JDK 17 or 21 and the Android SDK (platform 36, build tools 35.0.0):

```
cd DHTCrawlerPro
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew assembleRelease
python3 ../.github/verify_apk.py DHTCrawlerPro.apk app/build/outputs/apk/release/app-release-unsigned.apk
```

Without a `keystore.properties` file the build is left unsigned. The last line compares your build with an APK downloaded from torusapps.com or the Releases page.

## Security and privacy at a glance

- **Always encrypted.** The whole catalogue is encrypted with SQLCipher (AES-256), whether you set a password or not.
- **Key sealed in your phone's security chip.** If the catalogue file is copied off the phone, it can't be opened.
- **Vault-strength password.** Optional, checked with Argon2id, with growing waits after wrong guesses, an optional erase after 10, and fingerprint or face unlock.
- **Encrypted connections only.** Unencrypted (http://) traffic is blocked, and there's an optional VPN-only mode.
- **Locked means locked.** While the app is locked, the catalogue key is cleared from memory. Anything the crawler finds is encrypted before it is saved and can't be read until you unlock.
- **Passphrase-encrypted backups.** Move your catalogue to another phone without exposing it.
- **Checked, not claimed.** No adverts, no trackers, no analytics, no account. The [X-ray on torusapps.com](https://torusapps.com/dhtcrawlerpro/) gives DHT Crawler Pro a privacy score of 97 (Excellent).

## About DHT Crawler Pro

Everything in DHT Crawler, plus an Ultra crawler speed, room for 500,000 entries that clears out dead ones first, and a catalogue that is always encrypted, with an optional password protected like the Torus File Manager vault.

### Pro

- **Ultra speed:** A fifth speed above Extra fast: up to 600 DHT queries a second and 96 torrents' details fetched at once. It can use several GB a day, so by default it runs only on Wi-Fi while charging and drops to Extra fast at other times.
- **Room for 500,000:** The storage limit starts at 500,000 entries. When it is full, dead entries (no seeds reported) go first, oldest first. Favourites, your own imports and matches for saved searches with search words are kept.
- **Always encrypted:** The whole catalogue is encrypted with SQLCipher (AES-256). Its key is sealed in your phone's security chip, so the catalogue can't be read if it is copied off the phone.
- **Optional password:** Off until you turn it on. Checked with Argon2id like the Torus File Manager vault, with growing waits after wrong guesses, an optional erase after 10, and fingerprint or face unlock.
- **Keeps crawling while locked:** With a password set, the crawler carries on while the app is locked. New finds are encrypted on the phone straight away with a key only your password or fingerprint can open, and join your catalogue when you next unlock. The catalogue key is cleared from memory while locked.
- **Searches more of the DHT:** The DHT nodes slider goes up to 100,000, so Ultra has more of the network to sample.

### Finding

- **Background crawler:** Off until you switch it on. Runs with a notification you can stop from at any time, and picks up again after a restart if you left it on.
- **Your own imports:** Add .torrent files and magnet links. Every file is checked before it is saved.
- **Availability checks:** Ask the DHT how many people are sharing one entry, only when you tap Check.

### Your rules

- **When it runs:** Wi-Fi only, any allowed connection, or Wi-Fi and charging. Optional VPN-only mode.
- **Gentle on the phone:** Gentle, Normal, Fast, Extra fast or Ultra speed. Pauses for Battery Saver and low battery, with a daily mobile-data limit.
- **What it keeps:** Adult content and your blocked keywords skipped by default. A storage limit (500,000 to start) that never removes favourites or your own imports.
- **How far it searches:** Choose how many DHT nodes the crawler keeps in touch with, from 1,000 to 100,000 (10,000 to start).

### Keeping it

- **Search that works:** Whole words, word starts, phrases and words to leave out. Filter by type, size, seeds, how new and quality (4K, HDR, x265 and more), sort by seeds or size, and save searches that tell you about new finds.
- **Tidy results:** Site adverts trimmed from names, the 4K and 1080p copies of one episode grouped together, and junk hidden. The original name is always kept.
- **English titles:** Russian, Chinese and Japanese names shown in English, translated on your phone, and found with English words in Search.
- **Export and back up:** Export a search, your favourites or everything as a web page you can search offline, a spreadsheet, a magnet list or a database backup that opens on a computer and moves to another phone. Passphrase-encrypted backups too.

## Download the DHT Crawler Pro APK

- **Official download:** [torusapps.com/dhtcrawlerpro](https://torusapps.com/dhtcrawlerpro/), where you confirm you have read the note above before the APK downloads.
- **Needs:** Android 10 or later. **Works on:** phones, tablets, foldables.
- **Updates:** the free [Torus Apps](https://torusapps.com/torusapps/) app installs every Torus app and keeps them up to date.

## Privacy

| Adverts | Trackers | Internet access |
| :---: | :---: | :---: |
| None | None | Yes |

Full details: [privacy policy](https://torusapps.com/dhtcrawlerpro/privacy/) and [terms of use](https://torusapps.com/dhtcrawlerpro/terms/).

---

DHT Crawler Pro is developed by Jonathan Jackson, is open source under GPL-3.0, and is one of the free Android apps at [Torus Apps](https://torusapps.com/), all with no adverts and no tracking. Questions: [hello@torusapps.com](mailto:hello@torusapps.com).

If it's useful to you, you can [buy me a coffee](https://torusapps.com/coffee?from=github). Even one helps, and nothing is ever locked.
