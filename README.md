# SkyOps: Airport Gate Scheduling Platform

Concurrency-safe gate allocation with Redis caching, idempotent writes and live dashboards.
Java 21, Spring Boot 3.3, PostgreSQL 16, Redis 7 (Redisson), React + TypeScript + Tailwind.

The core problem: many dispatchers book gates at the same time during a peak, and a gate must never be double booked, even across several service instances and even if Redis fails.

## Architecture

```
                  +-----------------------------------------------+
                  |               Spring Boot API (/api/v1)       |
                  |                                               |
  React UI  ----> |  Controller -> Service                        |
  (SSE live  <--- |     |            |                            |
   updates)       |     |            +--> Redisson RLock per gate |-----> Redis 7
                  |     |            +--> Idempotency-Key store   |       - gate locks (watchdog)
                  |     |            +--> Cache-aside reads       |       - cached schedules (TTL)
                  |     |                 (versioned keys)        |       - idempotent responses (24h)
                  |     v                                         |
                  |  JPA repositories --------------------------- |-----> PostgreSQL 16
                  +-----------------------------------------------+       - source of truth
                                                                          - EXCLUDE USING gist
                                                                            (no overlapping slots)
```

Write path (`POST /api/v1/assignments`):
1. `Idempotency-Key` seen before? Replay the stored response, do nothing else.
2. Acquire Redisson lock for that gate (`lock:gate:{id}`, watchdog-renewed).
3. Check overlap, insert. The PostgreSQL exclusion constraint is the final guarantee.
4. Bump the cache version (invalidates all cached reads in O(1)), push an SSE event, release the lock.

Read path (`GET /api/v1/flights/schedule`, `/gates/availability`, `/gates/{id}/schedule`):
cache-aside, 60s TTL for schedules and 30s for availability (plus up to 20% jitter), and a `X-Cache: HIT|MISS` plus `X-Query-Time-Ms` header on every response.

## Run it

```bash
docker-compose up --build        # or: docker compose up --build
```
UI: http://localhost:5173  API: http://localhost:8080

For development: `docker compose up -d postgres redis`, then `cd backend && mvn spring-boot:run` and `cd frontend && npm install && npm run dev`.

## API and sample requests

```bash
# Gates free, occupied or in maintenance for a window (defaults to the next 2 hours)
curl -i "localhost:8080/api/v1/gates/availability?start=2027-01-01T10:00:00Z&end=2027-01-01T11:00:00Z"

# Book gate 1. The same Idempotency-Key always returns the same response (header Idempotent-Replay: true on retries)
curl -i -X POST localhost:8080/api/v1/assignments \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: 8f14e45f-ceea-4672-a1b9-0a2b3c4d5e6f' \
  -d '{"gateId":1,"flightNumber":"SK101","startTime":"2027-01-01T10:00:00Z","endTime":"2027-01-01T11:00:00Z"}'

# Same key, different body: 422. Same gate and time with a new key: 409 Conflict (RFC 7807 problem+json)
curl -i -X POST localhost:8080/api/v1/assignments \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: another-key' \
  -d '{"gateId":1,"flightNumber":"SK202","startTime":"2027-01-01T10:00:00Z","endTime":"2027-01-01T11:00:00Z"}'

# Flight schedule across all gates; look at X-Cache and X-Query-Time-Ms. Add &cache=false to force the database
curl -i "localhost:8080/api/v1/flights/schedule?from=2027-01-01T00:00:00Z&to=2027-01-02T00:00:00Z"

# Delay a flight by 30 minutes (rejected with 409 if it would hit the next flight at that gate)
curl -i -X PUT localhost:8080/api/v1/assignments/1/delay -H 'Content-Type: application/json' -d '{"delayMinutes":30}'

# Live events (Server-Sent Events)
curl -N localhost:8080/api/v1/events
```

| Method and path | Purpose |
|---|---|
| `GET /api/v1/gates` | List gates |
| `GET /api/v1/gates/availability` | Gate status for a window, cached |
| `GET /api/v1/gates/{id}/schedule` | One gate's allocations, cached |
| `GET /api/v1/flights/schedule` | All allocations in a window, cached |
| `POST /api/v1/assignments` | Book a gate (201 or 409), supports `Idempotency-Key` |
| `PUT /api/v1/assignments/{id}/delay` | Set total delay, shifts the slot |
| `DELETE /api/v1/assignments/{id}` | Cancel |
| `GET /api/v1/events` | SSE stream of gate changes |

Errors are RFC 7807 `application/problem+json`: 400 validation, 404 unknown gate or assignment, 409 conflict, 422 idempotency key reused with a different request.

## Tests

```bash
cd backend && mvn verify      # needs Docker for the Testcontainers tests
```
- Unit tests (JUnit 5 + Mockito): allocation service (happy path, overlaps, delays, maintenance, lock timeout), cache hits and misses, idempotency replays, lock degradation, controllers.
- Integration tests (real PostgreSQL and Redis): 100 threads at the service level, and **50 simultaneous HTTP requests for one gate and slot: exactly 1 returns 201 and 49 return 409**. Idempotent replay, key reuse with a different payload (422), cache invalidation after writes and maintenance gates are tested over HTTP, and an event published on one instance is shown to reach a browser connected to another.
- JaCoCo fails the build below 80% line coverage. Report: `backend/target/site/jacoco/index.html`.
- `ScheduleBenchmarkTest` logs P50 and P99 for cached vs uncached schedule lookups and writes `backend/target/benchmark-latency.txt`.

Load test with k6: `k6 run loadtest/k6-gates.js`. For the no-cache baseline restart the backend with `SKYOPS_CACHE_ENABLED=false`.

### Measured latency (fill in from your own run)

| Lookup (300 rows, 2000 samples) | P50 | P99 |
|---|---|---|
| Redis cache | | |
| PostgreSQL | | |

## Design decisions and trade-offs

**Why Redisson plus a database constraint, not `synchronized`?**
`synchronized` and `ReentrantLock` only protect one JVM. With two instances behind a load balancer they do nothing. Redisson's `RLock` is shared across instances and its watchdog renews the lease while the holder is alive and drops it if the holder crashes, so a dead node cannot hold a gate forever (a plain `SET NX` with a fixed TTL cannot do both). But any lock can fail: Redis can restart, a GC pause can outlive a lease. So the lock is only the fast path. The PostgreSQL `EXCLUDE USING gist (gate_id WITH =, tstzrange(start_time, end_time) WITH &&)` constraint is the guarantee: even with no lock at all, the database rejects an overlapping slot. If Redis is down the service keeps working, just with more database contention.

**Why not `@Version` optimistic locking for bookings?**
Optimistic locking detects two writers changing the same row. A double booking is two writers inserting different rows, so there is no row version to compare. An exclusion constraint is the right tool. This project uses no `@Version` and does not claim to.

**Why a global cache version instead of deleting keys?**
Any write could change any cached window (schedule, availability), and the cached keys are parameterised by time window, so there is no short list of keys to delete. Incrementing one counter invalidates everything in O(1). The version is read before the database load, so a slow reader that raced with a write stores its stale result under the old version, which nothing reads again. Trade-off: every write invalidates every cached read, which is fine for read-heavy gate boards but wasteful for write-heavy ones. Each cached read costs two Redis round trips (version, then value).

**Idempotency semantics.**
Only successful responses are stored (status, `Location`, body) for 24 hours. The key is bound to a SHA-256 fingerprint of the request: the same key with a different body gets **422** instead of silently replaying the wrong result. A retry while the first call is still running gets 409. A failed attempt releases the key so the client can retry. If Redis is down the service runs the request without deduplication (the constraint still prevents double booking).

**Server-Sent Events over Redis pub/sub, not WebSockets.** Updates only flow server to browser, and SSE reconnects automatically. Browsers connect to one instance, but a change can happen on any instance, so every instance publishes to a Redis channel and every instance forwards what it receives to its own browsers (tested with two instances over real Redis). If pub/sub is unavailable the event is delivered to local browsers only. Delivery is at-most-once: a browser that is disconnected during an event reloads on reconnect.

**Not modelled.** There is no separate `Flight` table: an allocation carries a `flightNumber`. Splitting out flights (origin, destination, aircraft) would be the next step but adds nothing to the concurrency design.
