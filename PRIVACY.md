# Privacy policy

Clever Audiobooks is an audiobook player for books you already have. It has no account, no ads and no analytics, and it doesn't collect anything about you. The only thing about your use of the app that can leave the phone is a bug report you choose to send.

Last updated: 6 December 2026 (bug reports and the activity log).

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

The service asks public catalogues and bookshops about the book: Wikidata, Open Library, the National Library of Poland, Apple's iTunes Search, lubimyczytac.pl and publio.pl. They see the service asking, not you. The app itself asks none of them: if the service can't be reached, the book is looked up later.

**Choosing a cover.** "Choose a cover" asks the lookup service for every cover the sources have, with the same title, author and language.

**Covers.** Cover pictures are downloaded from wherever the lookup found them (for example covers.openlibrary.org). That site sees your network address, as any website you visit does.

**Your own shared folders.** Books on a computer or NAS are read straight from it, over your network or your VPN. They go to no one else.

**Sync between devices.** Off unless you turn it on. When it's on, the app keeps a file in a hidden folder of your own Google Drive that only this app can see (Google calls it the app data folder); the app can't see anything else in your Drive. The file holds each book's title and author, where you are in it, stars, hidden books, sound, series corrections and language, and your listening statistics, along with the device's model name, so your other devices can carry on where you left off. Folders, shares and settings are not in it. Turning sync off removes this device's file. The file is stored by Google, under Google's privacy policy; it is never sent anywhere else.

**Shops.** In the edition installed outside Google Play, "Find to buy" opens a shop's search page in your browser, with the title or series you searched for. What happens there is up to the shop.

## Bug reports and the activity log

The app keeps an **activity log** on the phone: what it did over the last 7 days, to find out afterwards why something went wrong. It holds which books were loaded and played and when, the places in them, the player's state and errors, the sleep timer, sync, library scans, and the names and addresses of your shared folders (never their passwords). Each day older than a week is deleted. You can turn the log off in Settings → About, which deletes it.

If the app crashes or freezes, it saves a short crash report on the phone: the app and Android versions, the phone model, and where in the app's code it failed. Next time the app opens, it offers to send it.

Nothing is sent unless you send a report yourself: from the crash notice, or Settings → Report a problem. The report form lists what goes with it, and "Show what's sent" shows the report exactly as it will go:
- what you write, as you wrote it;
- the app and Android versions, the phone model and the time zone;
- your settings (not logins, passwords or your Google account) and whether the app can still reach each folder;
- diagnostics: the activity log, and the app as it is when you send: what's playing, the network type (Wi-Fi, mobile or VPN; never the network's name), which shared folders answer, background tasks, Android's battery limits on the app, sync status and storage space;
- the crash report, if there is one;
- Android's own log of the app (what Android and the app's parts noted recently about this app; an app can only read its own), unless you anonymize the report;
- your library, only if you tick "Include my library": every book, hidden ones too, with where you are in it, whether it's on the bedside table, finished or hidden, and its files and chapters.

**Anonymizing.** Tick "Anonymize private information" and every book title, author, series, chapter, file and folder name, and every shared folder's name and address in the report becomes a code such as `book-3fa9c1`, and Android's log is left out. A code is a keyed hash of the name with a secret that only your phone has: the same book has the same code in every report from your phone, so a problem can still be followed, but the code can't be turned back into the name, not even by trying likely titles. What you write yourself isn't changed.

Reports go to the Clever Audiobooks lookup service, where only the developer can read them. They are used only to fix problems, and deleted after 6 months at most. Nothing about the sender is added to them: no network address, no device ID.

A build of the app without the lookup service (for example, one you build yourself) opens a new GitHub issue instead, with what you wrote and the crash report (but not your settings, diagnostics or library), for you to read, edit and post yourself.

For the Play Store edition, Google Play also gathers crash reports, if you allowed Android to share usage and diagnostics data.

## Exporting and importing

"Export your places and settings" writes a file wherever you choose to save it. It holds your places, stars, statistics and settings. The addresses of shared folders are included, but their passwords are not.

## Children

The app isn't directed at children, and it collects no personal data from anyone.

## Changes and contact

Changes to this policy are made in this file. Its history is public in the project's repository.

Questions: open an issue at https://github.com/pies/clever-audiobooks/issues.
