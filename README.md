# Clever Audiobooks

An Android audiobook player for books on your phone and on your computer. It is made for books in
Polish and English: language detection, sorting and the shop links know only these two.

## Features

- **Library:** books in phone folders, on shared folders on the network (Windows, macOS and NAS
  file sharing over SMB, or a WebDAV share, see `server/`), or in zip
  files from web stores. Authors, series and covers come from the tags and from a lookup service
  (Wikidata, Open Library, the National Library of Poland, Apple, lubimyczytac.pl and Publio).
  Polish and English editions are kept apart.
- **Language:** from the tags or the lookups. If those can't tell, a small on-device Whisper model
  listens to a few seconds of the book.
- **Chapters:** read from MP4, MP3 (ID3 CHAP, cue sheets) and Nero chapter lists. In long books
  without them, Whisper listens for spoken "Chapter 12" while the phone charges.
- **Player:** a bar for the whole book with chapter marks, a slider for the current chapter,
  skip lengths you choose, smart rewind after a pause, and per-book speed.
- **Sound:** clear speech, louder, even volume and skip silence, each in steps, for all books or
  for one book.
- **Sleep timer:** fades out, steps back, starts over when you shake the phone, and can start by
  itself at night. "Fell asleep?" takes you back to where you last touched the phone.
- **Bedside table:** starred books, downloaded from the computer on WiFi while charging.
- **Series:** shows the next book in each series and tells you about gaps.
- **Android Auto:** browse, search and voice search, through the books that can play where you are (away
  from home: those on the phone). The player shows "Chapter 12 of 24" and a bar for the
  chapter; buttons for skips, chapters, clear speech, louder and speed show what is chosen. Sound and
  speed changed in the car are kept per book for the car, and follow the phone until changed there.
- **Bug reports:** from Settings or after a crash, with a week's activity log kept on the phone;
  shown before sending, and can be anonymized.
- **Statistics:** listening time, streaks and finished books.
- **Sync between devices:** places, stars, hidden books, sound, series corrections and listening
  statistics, through a hidden folder in your own Google Drive that only the app can see.
- **Backup:** positions, settings and chosen covers go to the Google account's Android backup;
  export and import as a file, for another phone or the other edition.

## Build

You need JDK 21, the Android SDK 37 with NDK 30.0.16248370 and CMake 4.1.2 (from the SDK Manager),
the whisper.cpp submodule (`third_party/`; if you cloned without `--recurse-submodules`, run
`git submodule update --init`), and [ninozaur-libs](https://github.com/pies/ninozaur-libs) (sound
processing shared with the other Ninozaur apps) checked out next to this repository:

```sh
git clone https://github.com/pies/ninozaur-libs
git clone --recurse-submodules https://github.com/pies/clever-audiobooks
cd clever-audiobooks
./gradlew assembleFullDebug
```

There are two editions: **full**, to install yourself, and **store** (`./gradlew bundleStoreRelease`)
for Google Play. Only the full edition has "Find to buy" links to shops.

Series, numbers and covers from the internet come from a lookup service. It is a separate, private
server, and there are no public keys for it. Without its address and key in `local.properties`
(`LOOKUP_API_URL`, `LOOKUP_API_KEY`) your build plays everything and reads series and covers from
the books' tags and folders, but finds nothing online, and the cover chooser offers only your
photos. (`LOOKUP_API_FULL_KEY` is an optional second key for the full edition.)

The build downloads the Whisper model (`ggml-tiny-q5_1.bin`, 32 MB) and checks its SHA-256. The
native library is built for arm64-v8a phones only.

Sync between devices signs in with Google. Your own build needs an OAuth client of type Android
in a Google Cloud project (with the Drive API turned on), for its app id and the SHA-1 of the key
it's signed with; nothing goes in the code.

Some defaults use the battery or storage, and you can turn each off in Settings:

- A book played from a share is downloaded whole, so it keeps playing away from the WiFi.
- Books on the bedside table are downloaded on WiFi while the phone charges.
- Whisper listens for spoken chapter titles in long books, only while the phone charges.

The app allows plain HTTP, because WebDAV shares on a home network usually have no HTTPS.

To use Android Auto with a build that doesn't come from the Play Store, turn on **Unknown sources**
in Android Auto's developer settings.

## Licence

MIT, see `LICENSE`. The sleep timer's chime is played on the FluidR3 GM soundfont (© 2000–2002, 2008 Frank Wen, MIT). whisper.cpp is MIT-licensed; the Whisper model is MIT-licensed by OpenAI.

## Privacy

No account, no ads, no analytics. Lookups send only a book's title, author and language. A bug report (only when you send one) holds what you write, the app and phone, your settings (without passwords), diagnostics (a week's activity log and the app's state), and your library if you put it in. It can be anonymized: names of books, authors, files, folders and shares become codes that can't be turned back. See [PRIVACY.md](PRIVACY.md).
