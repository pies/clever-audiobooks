# Clever Audiobooks

An Android audiobook player for books on your phone and on your computer.

## Features

- **Library:** books in phone folders, on shared folders on the network (Windows, macOS and NAS
  file sharing over SMB, or a WebDAV share, see `server/`), or in zip
  files from web stores. Authors, series and covers come from the tags and from Wikidata, Open
  Library, Audible and lubimyczytac.pl. Polish and English editions are kept apart.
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
- **Android Auto:** browse, search and voice search; skip, speed and sound buttons.
- **Statistics:** listening time, streaks and finished books.
- **Sync between devices:** places, stars, hidden books, sound, series corrections and listening
  statistics, through a hidden folder in your own Google Drive that only the app can see.
- **Backup:** positions, settings and chosen covers go to the Google account's Android backup;
  export and import as a file, for another phone or the other edition.

## Build

You need JDK 21, the Android SDK with NDK 30 and CMake, and the whisper.cpp submodule:

```sh
git clone --recurse-submodules https://github.com/pies/clever-audiobooks
cd clever-audiobooks
./gradlew assembleFullDebug
```

There are two editions. **full** also looks books up on Audible and lubimyczytac.pl, whose terms
don't allow that in a published app. **store** (`./gradlew bundleStoreRelease`) asks only open
sources (Wikidata, Open Library). Polish books get fewer series and covers in it.

The build downloads the Whisper model (`ggml-tiny-q5_1.bin`, 32 MB) and checks its SHA-256. The
native library is built for arm64-v8a phones only.

Sync between devices signs in with Google. Your own build needs an OAuth client of type Android
in a Google Cloud project (with the Drive API turned on), for its app id and the SHA-1 of the key
it's signed with; nothing goes in the code.

To use Android Auto with a build that doesn't come from the Play Store, turn on **Unknown sources**
in Android Auto's developer settings.

## Licence

MIT, see `LICENSE`. whisper.cpp is MIT-licensed; the Whisper model is MIT-licensed by OpenAI.

## Privacy

No account, no ads, no analytics. Lookups send only a book's title, author and language. See [PRIVACY.md](PRIVACY.md).
