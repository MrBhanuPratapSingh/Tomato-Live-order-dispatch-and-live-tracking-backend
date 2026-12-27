# Tomato Live — Round 2 Final Readiness Report

**Date:** 27 December 2026  
**Deadline:** 27 December 2026, 11:59 PM IST  
**Repository:** `MrBhanuPratapSingh/Tomato-Live-order-dispatch-and-live-tracking-backend`  
**Local Commit (`HEAD` / `origin/main`):** `25319640b39d882bf6b398cf1a881de805999271`  
**Production URL:** `https://tomato-live-demo.duckdns.org/`

> This report strictly separates **verified facts** (directly inspected code, local test runs, recorded simulation output, and prior deployment logs) from **assumptions or unverified items**. No production connections, deployments, `.env` edits, database mutations, or Git commits/pushes were performed during this audit.

---

## 1. Requirement-by-Requirement Completion Table

| # | Requirement | Status | Implemented? | Test Evidence (Verified) | Remaining Limitation | Safe Quick Fix? |
|---|---|---|---|---|---|---|
| 1 | **50,000 orders/day architectural scalability** | **PARTIAL** | Yes (modular monolith, DB indexes, Redis GEO + TTL, RabbitMQ + DLQ, batched dispatch queries) | `V2`–`V6` indexes verified; Redis `multiGet` + PG `findAllById` + grouped `countPendingOffersByRiderIds` implemented; local G2 runs passed at 5 and 200 orders | Not benchmarked at 50k orders/day. Single-instance in-memory `OrderTrackingHub`, in-memory redispatch cooldown map, and `DISPATCH_LISTENER_CONCURRENCY=1` limit horizontal scaling/peak fan-out. | No safe zero-risk code fix needed before deadline; document honestly (done). |
| 2 | **Nearest available rider assignment after `READY`** | **PASS** | Yes (`OrderReadyEvent` → RabbitMQ → `DispatchServiceImpl`, `DISPATCH_MAX_CANDIDATES=100`, radius `5.0 km`, 30s offer expiry, periodic & capacity-release redispatch) | `DispatchServiceImplTest` (14), `AutomaticRedispatchTest` (7), `OrderDispatchEventListenerTest` (6), `CapacityReleaseRedispatchListenerTest` (4), `UnassignedOrderRedispatchSchedulerTest` (2), `RiderLocationServiceImplTest` (20) — all passing; local G2 runs assigned 5/5 and 200/200 | Orders for a restaurant with no `restaurant_locations` row do **not** publish dispatch events (logged as error). Existing prod restaurant `Ramu` currently lacks pickup coordinates. | No code fix; restaurant must save pickup location via `PUT /api/restaurants/{id}/location`. |
| 3 | **No double assignment** | **PASS** | Yes (`SELECT ... FOR UPDATE` on `rider_offers` & `orders`, partial unique indexes `uk_rider_offers_one_pending_per_order` and `uk_rider_offers_one_accepted_per_order`, `uk_rider_offers_order_rider`, `@Version`) | `V4` migration verified; `RiderOfferControllerTest` (9) + `DispatchServiceImplTest` (14) passed; local G2 runs recorded **0 duplicate assignments** (5/5 and 10/10 duplicate-accept probes rejected) | Automated Maven tests use mocks/in-memory locking (no Testcontainers); real-DB uniqueness verified via local Docker Compose G2 runs. | None needed. |
| 4 | **Rider capacity enforcement** | **PASS** | Yes (conditional SQL `UPDATE ... WHERE active_order_count < max_capacity`, DB `CHECK (active_order_count >= 0 AND active_order_count <= max_capacity)`, pending unexpired offers counted toward capacity, atomic decrement on `DELIVERED` / assigned `CANCELLED`) | `V4` migration verified; `DispatchServiceImplTest` (14) passed; local G2 runs recorded **0 capacity violations** | None for single-order or multi-capacity assignment. | None needed. |
| 5 | **Customer live rider tracking (SSE)** | **PASS** | Yes (`GET /api/orders/{id}/track`, Bearer JWT only — no query-param tokens, `AFTER_COMMIT` events, heartbeats, offline detection, out-of-order GPS guard, `fetch` + `ReadableStream` frontend, Leaflet map) | `OrderTrackingControllerTest` (8), `OrderTrackingServiceImplTest` (7), `OrderTrackingHubTest` (10), `TrackingEventsAfterCommitTest` (6), `TrackingEventListenerTest` (3), `TrackingMaintenanceSchedulerTest` (2), `OrderTrackingIntegrationTest` (2); frontend `OrderTrackingPage.test.jsx` (6), `useOrderTracking.test.jsx` (2), `tracking.test.js` (6) — all passing | `OrderTrackingHub` is in-memory (single backend instance only). Nginx `proxy_buffering off` verified in prior production check. | None safe before deadline (Redis Pub/Sub is a major architecture change). |
| 6 | **ETA calculation** | **PASS** | Yes (`EtaCalculator`: Haversine × `1.3` road factor, `25.0 km/h`, `2 min` pickup buffer, `0.1 km` arrival threshold; phases `PREPARING`, `AWAITING_RIDER`, `TO_PICKUP`, `TO_DESTINATION`, `RIDER_OFFLINE`, `COMPLETED`, `CANCELLED`) | `EtaCalculatorTest` (11 passed) | Returns `null` when coordinates are missing or rider is offline (by design — avoids fabricated ETAs); uses road-factor heuristic rather than live traffic routing API. | None needed. |
| 7 | **Secure payment webhook verification** | **PASS** | Yes (`POST /api/payments/webhook`, raw-body `HmacSHA256` over `<t>.<rawBody>`, `MessageDigest.isEqual`, fail-closed blank secret, `±300s` replay tolerance, `uk_payment_webhook_events_event_id`, `compareTo` amount check, atomic `PENDING → PAID` + `PLACED → ACCEPTED`) | `PaymentPropertiesTest` (2), `PaymentWebhookSignatureVerifierTest` (6), `PaymentWebhookControllerTest` (4), `PaymentWebhookServiceImplTest` (9), `PaymentWebhookAfterCommitIntegrationTest` (2) — all passing; local G2 runs verified end-to-end signed webhooks | No external payment gateway sandbox (Stripe/Razorpay) or automated refund provider (`PAID → REFUND_PENDING` tracks manual/provider refunds). | None needed. |
| 8 | **JWT authentication & role-based access** | **PASS** | Yes (stateless HS256 JWT, `≥32`-byte secret validation, BCrypt passwords, `CUSTOMER`/`RESTAURANT`/`RIDER`/`ADMIN` roles, ownership checks, JSON `401` and `403` `ApiErrorResponse`, role-aware registration excluding `ADMIN`) | `AuthControllerTest` (8), `AuthServiceImplTest` (16), `PasswordServiceTest` (3), `JwtServiceTest` (9), `JwtAuthenticationFilterTest` (5), `CustomUserDetailsServiceTest` (6), `EvalActorsControllerDisabledTest` (3), `EvalActorsControllerEnabledTest` (8), `EvalActorsServiceImplTest` (6), `RestaurantLocationControllerTest` (10), `RiderLocationControllerTest` (10), `SupportControllerTest` (8) — all passing | No automatic `ADMIN` seeding (intentional least-privilege). Frontend `AuthContext` stores JWT in `sessionStorage`. | None needed. |
| 9 | **Reliable order creation & idempotency** | **PASS** | Yes (`POST /api/orders` requires `Idempotency-Key`, `UNIQUE (customer_id, idempotency_key)`, SHA-256 request hash conflict `409`, `DataIntegrityViolationException` fresh-tx fallback, backward-compatible `id`/`total` + `orderId`/`totalAmount` JSON fields, `GET /api/restaurants` dropdown, idempotent `POST /api/orders/{id}/cancel`) | `OrderControllerTest` (31), `OrderServiceImplTest` (35), `RestaurantLocationServiceImplTest` (7); frontend `DashboardPages.test.jsx` (14) — all passing | No `GET /api/orders` list endpoint or Cancel Order UI button yet (API exists). | None safe/needed before deadline. |

---

## 2. Backend, Frontend & Hygiene Verification Results (This Run)

| Check | Command | Exact Result |
|---|---|---|
| **Backend Maven test suite** | `mvn -f backend\pom.xml test` (Java 17.0.12) | **374 tests run, 0 failures, 0 errors, 0 skipped — `BUILD SUCCESS` (`01:00 min`)** |
| **Frontend Vitest suite** | `npm --prefix frontend test` | **14 test files passed (14), 109 tests passed (109), 0 failed (`46.50 s`)** |
| **Frontend production build** | `npm --prefix frontend run build` | **`vite build` succeeded in `4.33 s`** (`dist/index.html 0.47 kB`, `dist/assets/index-CCZBaJYL.css 51.22 kB`, `dist/assets/index-CUUnfdv2.js 637.65 kB`; existing `>500 kB` chunk-size warning remains) |
| **Local API health check** | `GET http://localhost:8080/api/health` | **Unavailable** (timed out — local Spring Boot backend is not running right now) |
| **Git secret hygiene scan** | `git ls-files` + `git grep` | **0 tracked `.env`, `.pem`, `.key`, `.log`, or dump files**; **0 AWS/private-key/JWT patterns**; **0 unexpected `whsec_` hits** (only `InvalidCredentialsException.java` matched substring `credential`) |

**Selected backend module counts (from Surefire reports in this run):**
- **Auth & Security:** `47` tests (`AuthControllerTest` 8, `AuthServiceImplTest` 16, `PasswordServiceTest` 3, `JwtServiceTest` 9, `JwtAuthenticationFilterTest` 5, `CustomUserDetailsServiceTest` 6)
- **Orders:** `66` tests (`OrderControllerTest` 31, `OrderServiceImplTest` 35)
- **Dispatch:** `42` tests (`RiderOfferControllerTest` 9, `DispatchServiceImplTest` 14, `AutomaticRedispatchTest` 7, `OrderDispatchEventListenerTest` 6, `CapacityReleaseRedispatchListenerTest` 4, `UnassignedOrderRedispatchSchedulerTest` 2)
- **Rider & Restaurant:** `47` tests (`RiderLocationControllerTest` 10, `RiderLocationServiceImplTest` 20, `RestaurantLocationControllerTest` 10, `RestaurantLocationServiceImplTest` 7)
- **Payments:** `23` tests (`PaymentPropertiesTest` 2, `PaymentWebhookSignatureVerifierTest` 6, `PaymentWebhookControllerTest` 4, `PaymentWebhookServiceImplTest` 9, `PaymentWebhookAfterCommitIntegrationTest` 2)
- **Tracking & ETA:** `49` tests (`OrderTrackingControllerTest` 8, `OrderTrackingServiceImplTest` 7, `OrderTrackingHubTest` 10, `TrackingEventsAfterCommitTest` 6, `TrackingEventListenerTest` 3, `TrackingMaintenanceSchedulerTest` 2, `OrderTrackingIntegrationTest` 2, `EtaCalculatorTest` 11)
- **AI Support (M7):** `40` tests (`SupportPropertiesTest` 3, `SupportControllerTest` 8, `SupportAskRequestTest` 4, `DelayReasonClassifierTest` 8, `DeterministicSupportAnswerGeneratorTest` 5, `ExternalLlmSupportAnswerGeneratorTest` 3, `SupportServiceImplTest` 4, `SupportToolServiceImplTest` 5)
- **Evaluator (M8):** `17` tests (`EvalActorsControllerDisabledTest` 3, `EvalActorsControllerEnabledTest` 8, `EvalActorsServiceImplTest` 6)

---

## 3. G2 Simulation Evidence (Local Only)

> **Important:** These local simulations validate dispatch correctness, duplicate rejection, and capacity invariants under burst traffic. They do **not** prove 50,000 orders/day production throughput.

| Run | Source | Assigned | Duplicates | Capacity Violations | Duplicate-Accept Probes Rejected | Latency (Avg / P50 / P95) | Failed Requests | Duration |
|---|---|---|---|---|---|---|---|---|
| **5 riders, 5 orders, capacity 2** | Previous user-verified local run | **5 / 5** | **0** | **0** | **5 / 5** | **889 ms / 880 ms / 907 ms** | **0** | **4.22 s** |
| **100 riders, 200 orders, capacity 3** *(Run 3, post-batching)* | Prior session verified run | **200 / 200** | **0** | **0** | Not recorded in summary | **8.18 s / — / 9.33 s** | **0** | — |
| **100 riders, 200 orders, capacity 3** *(Run 2, pre-batching)* | Prior session verified run | **200 / 200** | **0** | **0** | **10 / 10** | **16.26 s / 14.17 s / 32.82 s** | **0** | **62.56 s** |

Reproducible local command:

```powershell
# Start local docker compose services + Spring Boot backend (EVAL_ENABLED=true) first
node scripts/simulate-load.mjs --riders 5 --orders 5 --rider-capacity 2
```

---

## 4. Deployment Status (Based on Prior Verified Evidence — No New EC2 Connection Made)

From the immediately preceding deployment and verification turn (no production access was performed in this audit):
- **Deployed URL:** `https://tomato-live-demo.duckdns.org/`
- **Deployed Commit:** `25319640b39d882bf6b398cf1a881de805999271` (`main`)
- **Backend JAR SHA-256:** `6f14f08006ab90343b02ea2d54ee60f5d8ca774ba0b6491bbf7f5e01d04df4be` (`tomato-live` service `active`, `MainPID=2067046`)
- **Frontend Bundle:** `index-CUUnfdv2.js` (`637,649` B) + `index-CCZBaJYL.css` (`51,223` B); `.well-known/` preserved
- **Verified HTTPS Endpoints (prior turn):** `/`, `/orders`, `/login`, `/api/health` (`UP`), `/actuator/health` (`UP`), `/docs` (Swagger UI), `/v3/api-docs` (`200`, includes `GET /api/restaurants`, `POST /api/eval/actors`, and `OrderResponse` aliases), unauth `/api/restaurants` (`401` JSON), unauth `/api/orders/:id/track` (`401` JSON)
- **Docker Services (prior turn):** `tomato-live-postgres`, `tomato-live-redis`, `tomato-live-rabbitmq` all `Up 2 days (healthy)`
- **Nginx SSE Config (prior turn):** `proxy_buffering off`, `proxy_cache off`, `proxy_http_version 1.1`, `3600s` read/send timeouts on both `/api/` blocks
- **Backup Directory on EC2:** `/home/ec2-user/backups/tomato-live-rest-selector-20261227T121101Z`
- **Not verified in live browser session:** Authenticated customer dropdown check on production (requires existing customer sign-in).

---

## 5. Remaining Limitations & Honest Caveats

1. **50,000 orders/day not load-tested:** Current evidence covers up to 200-order local burst simulations; horizontal scaling requires replacing in-memory `OrderTrackingHub` with distributed pub/sub (e.g., Redis Pub/Sub) and tuning/testing `DISPATCH_LISTENER_CONCURRENCY`.
2. **Existing production restaurant lacks coordinates:** `Ramu` (`37dde8aa-9ebe-4836-9ba4-ac844fe17d0e`) had no row in `restaurant_locations` during the prior read-only DB inspection; orders for it cannot dispatch until the restaurant saves its location.
3. **Existing production order `e8b64508-2fd7-4857-b589-105da0dd9760`:** Observed as `PLACED` / `PENDING` (`499.85`) with zero webhook events. Not modified.
4. **No payment gateway sandbox / automated refunds:** Payments confirm via signed `POST /api/payments/webhook`; cancelling a `PAID` order moves it to `REFUND_PENDING` only.
5. **No Testcontainers or CI workflow:** Automated Maven tests use mocks/in-memory locking; real DB/Redis/RabbitMQ tests were executed manually via Docker Compose + `scripts/simulate-load.mjs`.
6. **External LLM disabled by default:** `SUPPORT_AI_ENABLED=false`; deterministic support answers always work, and external LLM calls are verified via mocked HTTP tests only.
7. **Post-evaluation security step:** Set `EVAL_ENABLED=false` in production (and local) `.env` once Round 2 evaluation concludes.
8. **Optional bonuses deferred:** 2-order route batching, surge-aware assignment, and rate limiting were intentionally deferred.
9. **Frontend bundle warning & minor UI gaps:** `index-CUUnfdv2.js` triggers Vite's `>500 kB` warning; no `GET /api/orders` list endpoint or Cancel Order UI button yet.
10. **Documentation updated locally (uncommitted):** `README.md`, `AI_USAGE.md`, `ARCHITECTURE.md`, and this file are modified/added locally and await your approval before committing/pushing.

---

## 6. Exact Steps for the AI Walkthrough / Evaluation Demo

1. **Open Swagger & Health (read-only):**
   - Show `https://tomato-live-demo.duckdns.org/api/health` and `/actuator/health` (`UP`).
   - Open `https://tomato-live-demo.duckdns.org/docs` to show grouped APIs (`Authentication`, `Orders`, `Payments`, `Rider Location`, `Rider Offers`, `Restaurant Location`, `Order Tracking`, `Support`, `Evaluator`).
2. **Walk through architecture (`ARCHITECTURE.md`):**
   - Explain modular monolith layout, Flyway `V1`–`V7` constraints (`uk_order_idempotency_customer_key`, partial unique indexes `uk_rider_offers_one_pending_per_order` & `uk_rider_offers_one_accepted_per_order`, `chk_rider_dispatch_active_count_bounds`, `uk_payment_webhook_events_event_id`).
   - Highlight Redis GEO + 60s last-seen TTL with `multiGet` batching, RabbitMQ DLX/DLQ with bounded retries, and `AFTER_COMMIT` SSE event delivery.
3. **Demonstrate security & payment-first enforcement:**
   - Show `SecurityConfig.java` (`401`/`403` JSON responses, Bearer-only SSE, conditional `EVAL_ENABLED`).
   - Show `PaymentWebhookSignatureVerifier.java` (raw-body HMAC-SHA256, `MessageDigest.isEqual`, `±300s` replay protection) and `OrderServiceImpl.java` (`PLACED → ACCEPTED` requires `PAID`).
4. **Demonstrate automated tests & local G2 simulation:**
   - Point to verified Maven (`374/374`) and Vitest (`109/109`) results.
   - Show `scripts/simulate-load.mjs` and the recorded 5/5 (`889 ms` avg, `907 ms` P95) and 200/200 (`8.18 s` avg, `9.33 s` P95, `0` duplicates, `0` capacity violations) simulation results.
5. **Show live frontend:**
   - Walk through `/`, `/login`, `/orders` (restaurant dropdown from `GET /api/restaurants`, `Idempotency-Key` order creation), `/riders` (5s GPS heartbeat + offer polling), `/orders/:id/track` (SSE + Leaflet map + ETA phases), and `/support` (hybrid deterministic/LLM order diagnostics).
6. **Be transparent on limitations:**
   - Single-instance SSE hub, `DISPATCH_LISTENER_CONCURRENCY=1`, no Testcontainers, `REFUND_PENDING` manual refund tracking, external LLM mocked-only, and post-eval `EVAL_ENABLED=false` cleanup.

---

## 7. Final Git Status & Changed-File List

No commits or pushes were made in this task. Current uncommitted documentation changes awaiting review/approval:

- **Modified:** `README.md` (updated test counts `374`/`109`, `index-CUUnfdv2.js`, `GET /api/restaurants`, `DISPATCH_MAX_CANDIDATES=100`, 5/5 + 100/200 G2 simulation table, `scripts/simulate-load.mjs` & `test-m4-live.ps1` tree entries, accurate known limitations)
- **Modified:** `AI_USAGE.md` (updated test counts `374`/`109` and build result, removed stale Docker/EC2 bullets)
- **Modified:** `ARCHITECTURE.md` (added `GET /api/restaurants` route rule, noted batched Redis/PG dispatch queries and bounded retry/DLQ defaults)
- **Added:** `ROUND2_FINAL_READINESS.md` (this report)

*(No application source files, migrations, `.env` files, or production configurations were modified.)*
