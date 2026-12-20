# Load tests

Benchmarks for Streamly's home feed and Elasticsearch search, using [k6](https://k6.io).

## Folder layout

- `scripts/`: k6 tests (`feed-test.js`, `search-test.js`, `prepare.js`) and PowerShell runners that also count SQL queries
- `data/`: seed data (`seed.sql`, `seed-usernames.json`) and search test inputs (typo cases, SQL `LIKE` baseline)

## How to run

1. Start MySQL and Elasticsearch: `docker compose up -d` (from the repo root)
2. Seed data (from this folder): `Get-Content -Raw .\data\seed.sql | docker exec -i streamly-mysql-1 mysql -uroot -proot streamly`
   (2,000 users, 40,000 posts, ~320K likes, 120K comments)
3. Start the backend from `backend/` with `DB_PASSWORD=root`. The feed signs a media URL for every post; signing
   is local, so dummy `AWS_ACCESS_KEY_ID` / `AWS_SECRET_ACCESS_KEY` values are enough for these tests.
   On startup the app re-indexes all posts and users into Elasticsearch.
4. From this folder (Windows PowerShell):
   - `k6 run scripts/prepare.js` once: creates the `loadtester` account and follows 50 seeded users
   - `powershell -ExecutionPolicy Bypass -File .\scripts\run-feed-test.ps1`: feed test (10 s warm-up, then 30 s measured) and SQL SELECTs per request
   - `powershell -ExecutionPolicy Bypass -File .\scripts\run-search-test.ps1`: typo recall + search load test, plus the SQL `LIKE` baseline

## Results

Local machine: Windows 11, Docker Desktop (MySQL 8.4, Elasticsearch 9.1), Java 25, Spring Boot 4.1. 50 concurrent users, 30 s, 0 failed requests in every run.

### Home feed: N+1 query fix (`GET /api/posts?size=20`)

Before, every post on a page triggered 3 extra queries (like count, liked-by-me, comment count) plus a lazy load of
its author, and each page ran a separate `COUNT(*)`. The fix: `@EntityGraph` to fetch authors with the posts,
three batched `GROUP BY` / `IN` queries for the whole page, and `Slice` instead of `Page`.

| | Before | After | Change |
|---|---|---|---|
| SQL SELECTs per request | 79.2 | 5.0 | -94% |
| Throughput | 66 req/s | 218 req/s | 3.3x |
| p95 latency | 879 ms | 265 ms | -70% |
| Average latency | 747 ms | 226 ms | -70% |

`PostServiceTest.feed_buildsWholePage_withBatchQueries_notOneQueryPerPost` fails if per-post queries come back.

### Search: typo tolerance (Elasticsearch `fuzziness: AUTO`)

200 usernames sampled from the seed data, each searched with one random typo (insertion, deletion, substitution or
transposition). A hit means the intended user is in the top 10 results.

| | Hits |
|---|---|
| Elasticsearch fuzzy search | 200 / 200 (100%) |
| SQL `LIKE '%query%'` on the same typos | 11 / 200 (5.5%) |

### Search under load (40,000 posts, 2,000 users indexed)

| | avg | p95 | p99 |
|---|---|---|---|
| User search | 16.9 ms | 42.8 ms | 75.3 ms |
| Post search (Elasticsearch + MySQL hydration) | 159.9 ms | 209.9 ms | 279.3 ms |

499 searches/s overall.
