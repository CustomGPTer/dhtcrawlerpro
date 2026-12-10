## DHT Crawler Pro 1.0.0

The first release of DHT Crawler Pro: everything in DHT Crawler, with more speed and more protection.

- **Ultra speed.** A fifth crawler speed above Extra fast: up to 600 DHT queries a second and 96 torrent details fetched at once. It can use several GB a day, so by default it runs only on Wi-Fi while the phone is charging and drops to Extra fast at other times (you can change this). The DHT nodes slider now goes up to 100,000.
- **Up to 500,000 entries (the new default).** When the limit is reached, dead entries (no seeds reported) go first, oldest first. Favourites, your own imports and anything matching a saved search with search words are kept. Counts and the clear-out are built to stay quick at that size.
- **Always encrypted.** The whole catalogue is encrypted with SQLCipher (AES-256), using a key sealed in your phone's security chip, so it can't be read if it is copied off the phone.
- **Optional password, off by default.** The same protection as the Torus File Manager vault: Argon2id (64 MB, 3 passes), growing waits after three wrong passwords (up to 3 hours, and a restart doesn't shorten them), an optional erase after 10 wrong passwords, and optional fingerprint or face unlock.
- Installs alongside DHT Crawler and starts with an empty catalogue.

Download DHTCrawlerPro.apk below, or from https://torusapps.com/dhtcrawlerpro/
