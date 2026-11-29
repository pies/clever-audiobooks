# Roadmap

Planned features for Clever Audiobook Player, in a sensible build order. Each has a short note on how.

## Playback

1. **Chapters inside files**
   - Read the chapter lists in M4B/M4A files (MP4 chapter atoms) and in Libation MP3s (a CUESHEET tag with times).
   - The player gets a chapter list, previous/next chapter, and the chapter title.
   - "End of chapter" in the sleep timer stops at the real end of the chapter, not at the end of the file.
2. **Chapters found by Whisper**
   - Applies to files without a chapter list.
   - While charging, listen for spoken chapter announcements ("Chapter 12", "Rozdział 12") and save them as chapters.
   - A few minutes per book.
3. **Smart rewind**
   - When playback resumes, step back by an amount that grows with the pause: a few seconds after a short pause, about 30 s after a night, about a minute after a week.
   - The steps can be set in Settings.
4. **"Where did I fall asleep?"**
   - While the sleep timer runs, remember the last time you did something (a tap, a shake, a pause).
   - Next time, offer to jump back there.
5. **Even volume**
   - Level out loud and quiet recordings with a loudness compressor and limiter.
   - Optionally skip long silences, but not at the start or end of a file or chapter.
   - Both are in Settings, and can be overridden for a single book.
6. **Speech clean-up and equaliser**
   - **Clean-up:** cut rumble below about 90 Hz, lift the presence range (2–4 kHz), and soften sibilants. On Android's DynamicsProcessing (API 28+): a multiband EQ, a compressor and a limiter.
   - **Presets in Settings:** Flat (the default), Speech clarity, Bass cut, Car, and Night (quieter, more compressed). The default preset can be changed, and presets can be edited.
   - **Per-book preset:** each book can have its own preset, otherwise it uses the default.
   - **Choosing:** the preset can be picked on the player screen, and in Android Auto with a button that cycles through presets.
7. **Automatic night sleep timer**
   - Start the sleep timer whenever playback starts within a set time window (e.g. 22:00–6:00).
   - The window is set in Settings.

## Library

8. **Mark as finished / not started**
   - From the long-press menu and the player.
   - Finished books leave the bedside table (if they were put there automatically) and show a tick.
   - "Not started" resets the position.
9. **Series awareness**
   - **Next book:** when you finish a book, the next one in its series goes onto the bedside table. If you don't have it, the app offers a store search.
   - **Gaps:** the library shows missing books in a series ("Discworld: 9 missing").
   - **Next download:** on WiFi, the next book in the series is downloaded from the computer before you finish the current one.
10. **Automatic downloads for the bedside table**
    - On WiFi and while charging, download the books on the bedside table that are on the computer.
    - Remove downloads of finished books after a while.
    - Storage use is shown in Settings.
11. **Statistics**
    - Listening time per day and per book, streaks, books finished.
    - When you'll finish the current book at your usual pace.

## Car

12. **Better Android Auto**
    - Voice search ("play The Long Earth").
    - Bedside table, series and authors to browse.
    - Speed and equaliser preset buttons.
    - No sleep timer in the car.

## Screens

13. **Settings screen**
    - **Moves out of the other screens:** library folders, computer shares, sleep timer defaults (fade, step back, shake), the night window, skip lengths, smart rewind, volume levelling, equaliser presets, automatic downloads, and language detection on or off.
    - **Stays in the other screens:** home keeps the bedside table and library link, and the player keeps play controls, the sleep timer, speed and the equaliser preset.
