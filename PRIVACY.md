# Privacy policy

Clever Audiobooks is an audiobook player for books you already have. It has no account, no ads and no analytics, and it doesn't collect anything about you.

Last updated: 29 November 2026 (sync between devices added).

## What stays on your phone

Everything about you and your listening stays on the phone, in the app's own storage:

- your library, and where you are in each book;
- stars, finished and hidden books;
- listening statistics;
- settings, including the addresses, user names and passwords of shared folders.

Android's own backup may copy the app's data to your Google account, if you have backup turned on. That copy is managed by Google, not by this app.

The app can listen to a book to tell its language, or to find spoken chapter titles ("Chapter 12"). This happens on the phone, with a speech model that ships inside the app. No audio leaves the phone.

## What goes online, and why

**Book lookups.** To find a book's series, its number in the series, its language and a cover, the app sends the book's title, its author, its language (if known), and whether it already has a cover. Nothing else goes with them: no device ID, nothing about you, and nothing about your other books.

They go to the Clever Audiobooks lookup service. The service:
- keeps what it learns about books, so the next person asking about the same book gets the answer straight away;
- keeps nothing about who asked: request logs, including addresses, are not stored;
- limits how often one caller can ask. For that it tells callers apart by their network address, but only in memory, scrambled, and forgets it after ten minutes.

If the lookup service can't be reached, the app asks these public catalogues itself, with the same title and author:
- Wikidata (wikidata.org);
- Open Library (openlibrary.org);
- the National Library of Poland (data.bn.org.pl);
- Apple's iTunes Search (itunes.apple.com).

The edition installed from outside the Play Store also asks Audible (api.audible.com) and lubimyczytac.pl.

Each of these services sees your network address, as any website you visit does, and has its own privacy policy.

**Covers.** Cover pictures are downloaded from wherever the lookup found them (for example covers.openlibrary.org).

**Your own shared folders.** Books on a computer or NAS are read straight from it, over your network or your VPN. They go to no one else.

**Sync between devices.** Off unless you turn it on. When it's on, the app keeps a file in a hidden folder of your own Google Drive that only this app can see (Google calls it the app data folder); the app can't see anything else in your Drive. The file holds each book's title and author, where you are in it, stars, hidden books, sound, series corrections and language, and your listening statistics, along with the device's model name, so your other devices can carry on where you left off. Folders, shares and settings are not in it. Turning sync off removes this device's file. The file is stored by Google, under Google's privacy policy; it is never sent anywhere else.

**Shops.** "Find to buy" opens a shop's search page in your browser, with the title or series you searched for. This is only in the edition installed from outside the Play Store. What happens there is up to the shop.

## Crash reports

If the app crashes, it saves a short report on the phone. The report holds:
- the app and Android versions;
- the phone model;
- where in the app's code it failed.

Next time the app opens, it asks whether to send the report. "Send report" opens a new GitHub issue with the report filled in, for you to read, edit and post yourself. Nothing is sent without that. For the Play Store edition, Google Play also gathers crash reports, if you allowed Android to share usage and diagnostics data.

## Exporting and importing

"Export your places and settings" writes a file wherever you choose to save it. It holds your places, stars, statistics and settings. The addresses of shared folders are included, but their passwords are not.

## Children

The app isn't directed at children, and it collects no personal data from anyone.

## Changes and contact

Changes to this policy are made in this file. Its history is public in the project's repository.

Questions: open an issue at https://github.com/pies/clever-audiobooks/issues.
