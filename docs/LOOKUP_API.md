# Centralized lookup API

The app will ask a lookup service for a book's series, number, language and cover, instead of
asking every source itself. The service lives in its own project: `~/Work/Ninozaur/AudiobookAPI`
(Go, hosted on Google Cloud Run). See its README for the server side.

Status: **server skeleton running (Wikidata only); not yet used by the app.**

## Decisions

- **Go service on Cloud Run**, scaling to zero, max 2 instances: effectively free for personal use.
- **Private for now:** callers send an `X-API-Key` header. Built so it can be opened to the
  published app's users later.
- **Stores only book data, never anything about users.** No accounts, no IP logs. Caches are keyed
  by the book. This keeps the GDPR burden near zero.
- **Sources:** Wikidata, Biblioteka Narodowa, Apple iTunes Search, Open Library, and lubimyczytac.pl
  by gentle scraping. The cache means each book is fetched once, so this is far gentler than every
  phone scraping. The Play Store app stays clean: it only calls this API. The terms-of-service risk
  of scraping sits with the server operator.
- **Two cache layers:** raw fetched pages (so new parsing code can be re-run without fetching
  again; re-fetched after 180 days) and per-book results.
- **Targeted re-fetch:** a series page cached before a new book joined the series is re-fetched
  when a lookup can't find the book in it.

## Contract the app uses

`GET /v1/lookup?title=&author=&lang=` with header `X-API-Key` → JSON:

```json
{"series":"Discworld","index":21,"language":"en","author":"Terry Pratchett",
 "title":"Jingo","coverUrl":"…","source":"Wikidata","cachedAt":"…"}
```

`lang` is optional. The app sends only title, author and language.

## App integration (to do)

- `LookupWorker` asks the API first. On an answer it fills series, number, language and cover.
- If the API is unreachable, it falls back to the current on-phone lookups, so the app works
  exactly as today when the server is down.
- The API base URL and key come from build config (kept out of git, like `local.properties`).

## Plan

1. ✅ Server skeleton: Wikidata, raw-page and result caches, targeted re-fetch, API key, Dockerfile.
2. Persistent storage: Firestore (results), Cloud Storage (raw pages, covers). Needed before
   deploying, since Cloud Run loses memory when it scales to zero.
3. Port the other sources: Biblioteka Narodowa, Apple, Open Library, lubimyczytac.
4. Deploy to Cloud Run with a budget alert.
5. App asks the API first, with fallback.
