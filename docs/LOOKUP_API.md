# Centralized lookup API — design

A small public web service that looks up a book's series, number, language and cover from the open
sources, caches the answer, and serves it to every install of the app. The app asks this service
first and only falls back to looking things up on the phone.

Status: **design agreed, not built.** Scope: a public API the Play Store app also uses.

## Why

- **Shared cache.** Each book is looked up once, ever, across all users, then served instantly.
- **Hidden keys.** API keys (Google Books, later Hardcover) stay on the server, never in the APK,
  so keyed sources become usable.
- **Change logic without a release.** Add a source or fix a match server-side; no reinstall.
- **Shared corrections.** A series or name fixed once is right for everyone.
- **Kind to upstreams.** One polite caller instead of every phone.

## What it must not do

- **No shop scraping on the server.** Audible and lubimyczytac.pl don't allow automated use. A
  server scraping them concentrates that risk, so the service uses only open sources: Wikidata,
  Biblioteka Narodowa, Apple's iTunes Search, Open Library (and Google Books once keyed).
- The app's **full edition** (sideloaded, the author's own phone) may still fall back to the local
  shop scrapers for what the API didn't find. The **store edition** uses only the API.

## Architecture

```
  app (LookupWorker)  ──HTTPS──▶  Ktor API  ──▶  open sources (Wikidata, BN, Apple, OpenLibrary, …)
         │                           │
         └── falls back to           └── SQLite cache (results + cover files)
             direct/open + (full edition) shops, if the API is unreachable
```

- **Shared code.** A pure-JVM Gradle module `:lookup` holds `BookInfo`, `BookService`, the service
  objects, the HTTP helper and the title/author matching. Both the Android app and the Ktor server
  depend on it, so the match logic is written once. Android-only pieces (Room name cache,
  `LookupWorker`, `translateSeries`, `BuildConfig`) stay in the app; `android.text.Html` is
  replaced by a pure-Kotlin HTML-entity decoder in `:lookup`.
- **Server:** Ktor (Netty), Kotlin. Small, same language as the app.

## API

- `GET /v1/lookup?title=&author=&lang=` → one JSON result:
  ```json
  { "series": "Discworld", "index": 21, "language": "en",
    "coverId": "a1b2…", "names": { "author": "Terry Pratchett", "title": "Jingo" },
    "source": "wikidata", "cachedAt": "2026-11-29T…Z" }
  ```
  `lang` is optional (`pl`/`en`); the server resolves it when missing, as the app does now.
- `GET /v1/cover/{coverId}` → the cached cover image (the server fetches and stores open-source
  covers, so the app gets a stable URL that doesn't depend on the upstream staying up).
- `GET /v1/health` → ok.

The app sends **only** title, author and language. Covers it already has (from the audio files)
stay on the phone; it asks the API only for what it's missing.

## Cache and data model

- SQLite (one file; Postgres only if it outgrows it).
- `results(key PRIMARY KEY, series, index, language, cover_id, author_name, title_name, source,
  fetched_at)`, where `key` is the normalized `title | author | lang`.
- `covers(id, bytes, content_type, source_url)`.
- A result is re-fetched after, say, 180 days, so slow-moving upstream fixes trickle in.
- A tiny `corrections` table (hand-edited) overrides results by key.

## Privacy / GDPR

Public, and the author is in the EU, so the service is built to hold **no personal data**:

- It receives only book titles, authors and language — not personal data, and nothing identifying
  the user.
- **No user ids, no accounts, no IP logging.** Access logs, if any, drop the client IP.
- The cache is keyed by the book, never by who asked.
- A short privacy note on the API's page states exactly this.

Keeping the service free of user data is what keeps the GDPR burden near zero; don't add analytics
or per-user features without revisiting this.

## Hosting

- A small **VPS** (e.g. Hetzner, ~€4/mo): stable IP, uptime, isolated from the home network. The
  home server stays for the private WebDAV share.
- A subdomain of the author's domain, e.g. `https://books-api.ninozaur.com`, with TLS
  (Let's Encrypt / Caddy).
- Rate-limit per IP to stay polite to upstreams; honor their `Retry-After` as the app already does.

## App integration

- `LookupWorker` calls `GET /v1/lookup` first. On a hit, it fills series/number/language/cover and
  stops. On a miss or an unreachable server, it falls back to the current path: open sources, plus
  the shops in the full edition.
- The API base URL is a build config value, overridable in Settings for testing.
- Backwards compatible: if the service is down, the app still works exactly as it does today.

## Phased plan

1. **Extract `:lookup`** (pure-JVM module), app depends on it; app behaviour unchanged. Safety net:
   the existing unit tests and `LookupComparison`.
2. **Ktor server** using `:lookup`, open sources only, SQLite cache, `/v1/lookup` + `/v1/cover`.
   Run locally, compare its answers to the app's with the same harness.
3. **App calls the API first**, falls back as above. Behind a build flag, off until the server is up.
4. **Deploy** to the VPS with TLS and a privacy page; turn the flag on; watch.
5. Later: Google Books (keyed, covers), a `corrections` table, maybe shared name cache.
