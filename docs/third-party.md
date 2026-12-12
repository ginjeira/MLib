# Third-party software

[Documentation](README.md) · **English**

| Component | Version / source | License |
| --- | --- | --- |
| TDLib Android | `d1085f9cebc5a62379991ae1652673954f229c1f`, [tdlib/td](https://github.com/tdlib/td) | Boost 1.0 |
| OpenSSL Android | `openssl-3.5.6`, [openssl/openssl](https://github.com/openssl/openssl) | Apache 2.0 |
| Kotlin | 2.4.20 | Apache 2.0 |
| kotlinx.coroutines | 1.10.2 | Apache 2.0 |
| Compose Multiplatform / Skiko | Pinned Gradle dependencies in root and desktop build files | Apache 2.0 |
| AndroidX / Media3 | Exact versions in `app/build.gradle.kts` | Apache 2.0 |
| Coil | 3.3.0 | Apache 2.0 |
| Haze / Haze Glass | 2.0.1, [chrisbanes/haze](https://github.com/chrisbanes/haze) | Apache 2.0 |
| Fluent Emoji artwork | 40 cropped/resized 3D PNGs from [microsoft/fluentui-emoji](https://github.com/microsoft/fluentui-emoji/tree/1ffb34c752ecf5d402f04cfb4b392c77f57c54bc/assets); default yellow hand variants | MIT, copyright Microsoft Corporation |
| SQLite (TDLib) | Upstream bundled version | Public domain |
| Desktop TDLib prebuilts | `prebuilt-tdlib` 0.1008067.0 | Boost 1.0 for TDLib; bundled components retain their licenses |
| libmpv / FFmpeg desktop runtime | [mpv-prebuilt](https://github.com/jason-yau/mpv-prebuilt/releases/tag/20260906162952), libmpv 0.41.0 LGPL assets | LGPL 2.1+ and component licenses |
| SQLite JDBC | 3.50.3.0 | Apache 2.0 / BSD-2-Clause; SQLite is public domain |
| JNA / JNA Platform | 5.17.0 | Apache 2.0 or LGPL 2.1+ |
| java-keyring | 1.0.4 | BSD-3-Clause |
| jaudiotagger | 3.0.1 | LGPL 2.1+ |
| Nucleus media-control / core-runtime | 2.5.0, [Nucleus](https://github.com/NucleusFramework/Nucleus/tree/v2.5.0) | MIT; bundled code retains its notices |
| Apache Commons Compress | 1.28.0; Commons Lang 3.18.0, IO 2.20.0 and Codec 1.19.0 | Apache 2.0 |
| ZXing core | 3.5.4 | Apache 2.0 |
| libphonenumber | 9.0.41 | Apache 2.0 |
| JSON-java | 20250517 | Public domain |
| Bundled desktop Java runtime | JDK 21 distribution used by the build runner | GPL 2 with Classpath Exception and component notices |
| Windows installer packaging | [Inno Setup 6.4.3 sources](https://github.com/jrsoftware/issrc/tree/is-6_4_3) | [Inno Setup License](https://github.com/jrsoftware/issrc/blob/is-6_4_3/license.txt); copyright Jordan Russell 1997–2025 and Martijn Laan 2000–2025; free for commercial and noncommercial use |

Android native libraries are compiled from upstream sources. `JsonClient.java`
is a reduced JNI declaration compatible with the upstream interface. Native
license texts and notices are included in APK assets. Desktop uses pinned,
checksum-verified prebuilts without a local native toolchain. Upstream and MLib
license texts and additional notices are in application resources under
`licenses/`; JVM dependencies retain their notices inside their JARs and Java's
notices are under the bundled runtime's `legal/` directory.

LGPL dependencies are supplied as separate libraries/JARs and can be replaced.
Sources and build instructions for the pinned audio binaries are available from
the linked mpv-prebuilt release; jaudiotagger sources are available through
[Maven Central](https://repo.maven.apache.org/maven2/net/jthink/jaudiotagger/3.0.1/).

UI icons use Material Icons. Compose supplies platform font handling. There are
no Spotify logos, Telegram logos, bundled music files or AI-generated album covers.
The Fluent Emoji notice is retained in `shared/licenses/Fluent-Emoji-MIT.txt`
and included in Android APK assets and desktop `resources/licenses/`.

The inherited Takopi plush artwork is not used by the MLib visual identity. The
historical notice remains at `shared/licenses/Takopi-artwork-NOTICE.txt` for legal
traceability but is no longer copied into Android or desktop packages. MLib artwork
is original project material.

The manually imported development recording is [The Entertainer by Scott Joplin](https://commons.wikimedia.org/wiki/File:%22The_Entertainer%22,_by_Scott_Joplin_(1902,_Ragtime_piano).opus), marked public domain on Wikimedia Commons. The audio is not part of the repository or APK.

## Radio directory data

Global radio search also uses TuneIn/RadioTime's public OPML/JSON endpoints
(`opml.radiotime.com`), read-only and without an API key. Requests are rate-limited
to one every 250 ms per client, search results are cached for ten minutes, and
station names/imagery are shown with a “via TuneIn” attribution. There is no
scraping, no background crawl and no stream body download beyond the small
directory response. Operators can disable the source with the
`radio_tunein_enabled` preference (default `true`); when disabled, search uses
Radio Browser only.

## Podcast discovery and feeds

Podcast discovery uses the **iTunes Search API** (`itunes.apple.com/search`)
keyless: requests carry only the user's query terms, results are rate-limited and
cached, and no API key is bundled. Show artwork and metadata are shown with a
“Data from Apple Podcasts” attribution. Apple's terms and rate limits apply to
this external dependency.

Discover also opens with the **Apple Top Podcasts** chart from
`rss.marketingtools.apple.com` for the device region, plus category charts. The
chart RSS is fetched keyless and enriched with the **iTunes lookup**
(`itunes.apple.com/lookup`) for artwork/metadata, with results cached and
rate-limited, and shown under the same “Data from Apple Podcasts” attribution.
Apple's terms and rate limits apply to both endpoints.

Subscriptions use publisher **RSS/Atom** feeds fetched directly from the feed
URL; the app does not scrape web pages or directory sites. Audio is played from
HTTPS-only enclosures, and feed content is stored only as the local subscription
catalogue (shows, episodes, progress) — there is no archival of feed bodies
beyond that subscription storage. No account data is sent to Apple or to feed
publishers.
