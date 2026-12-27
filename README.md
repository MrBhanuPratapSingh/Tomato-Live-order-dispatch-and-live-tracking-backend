# Tomato Live

Order Dispatch and Live Tracking platform built as a **modular monolith** with Java 17, Spring Boot 3.4, React 19 + Vite, Leaflet, PostgreSQL 16/PostGIS, Redis 7, and RabbitMQ 3.13.

> **Current status: M1–M8 + Automatic Redispatch, Role-Aware Registration & Order Cancellation implemented (automated tests verified)**
> - **M1 / M2 — Auth & Order Management**: JWT authentication, RBAC, role-aware registration (`CUSTOMER`, `RESTAURANT`, `RIDER`; `ADMIN` rejected), idempotent order creation, role-checked status transitions with optimistic locking (`@Version`), and idempotent order cancellation (`POST /api/orders/{id}/cancel`).
> - **M3 — Rider Location**: Redis GEO live coordinates with a 60-second last-seen online TTL (no PostgreSQL GPS history) and a 5-second frontend GPS heartbeat (`useRiderHeartbeat`).
> - **M4 — Automatic Rider Dispatch & Redispatch**: RabbitMQ `OrderReadyEvent` dispatch, expiring `rider_offers`, reject/expiry fallback, periodic unassigned-`READY` redispatch, `AFTER_COMMIT` capacity-release redispatch (on `DELIVERED` and assigned-order cancellation), and PostgreSQL atomic capacity/assignment locking.
> - **M5 — Live Order Tracking & ETA**: Authenticated SSE stream (`GET /api/orders/{id}/track`) backed by an in-process tracking hub, Haversine ETA calculator, and React + Leaflet customer tracking UI.
> - **M6 — Payment Webhook Integration**: Payment-first acceptance rule (`PLACED → ACCEPTED` requires `PAID`), HMAC-SHA256 `X-Signature` verification over the raw request body, timestamp replay protection, database-backed webhook idempotency, and `PAID → REFUND_PENDING` tracking on cancellation (no automatic refund).
> - **M7 — AI-Powered Customer Support**: `POST /api/support/ask` with read-only diagnostic tools, deterministic delay reason classification, always-on deterministic answers, and optional external LLM synthesis (disabled by default) with safe fallback.
> - **M8 — Evaluator Hook**: Conditional `POST /api/eval/actors` endpoint behind `EVAL_ENABLED=false` for automated evaluation runs.

## Project Structure

```text
Tomato-Live/
├── backend/                  # Spring Boot 3.4 (Java 17, Maven) modular monolith
│   ├── src/main/java/com/tomatolive/
│   │   ├── config/           # Security, CORS, OpenAPI, Redis, RabbitMQ
│   │   ├── common/           # Health endpoint, ApiErrorResponse, GlobalExceptionHandler
│   │   ├── security/         # JwtService, JwtAuthenticationFilter, CustomUserDetails
│   │   └── modules/          # auth, order, rider, restaurant, dispatch, tracking, payment, support, eval
│   ├── src/main/resources/
│   │   ├── application.yml
│   │   └── db/migration/     # Flyway migrations V1–V7
│   ├── test-order-cancellation.ps1
│   ├── test-payment-webhook.ps1
│   ├── test-invalid-payment-webhook.ps1
│   └── test-m4-live.ps1
├── scripts/
│   └── simulate-load.mjs     # Local G2 load & concurrency simulator (guarded against prod)
├── frontend/                 # React 19 + Vite 6 + Tailwind CSS 4 + React Router 7 + Leaflet + Axios + Vitest
├── docker-compose.yml        # PostgreSQL 16 (PostGIS), Redis 7, RabbitMQ 3.13
├── .env.example              # Root environment variable template
├── README.md
├── ARCHITECTURE.md
└── AI_USAGE.md
```

## Prerequisites

- **Java 17** (JDK 17)
- **Apache Maven** 3.9+
- **Node.js** 18+ and **npm**
- **Docker Desktop** with Docker Compose

## Quick Start (Windows PowerShell)

Run all commands from the `Tomato-Live` root folder unless noted otherwise.

### 1. Create environment files

```powershell
Copy-Item .env.example .env
Copy-Item frontend\.env.example frontend\.env
```

Edit `.env` and replace placeholder (`change_me_*`) values with your own local credentials. Never commit `.env` files.

**Important environment rules:**
- `JWT_SECRET` **must be at least 32 bytes** (256 bits) for HS256; backend startup fails if it is blank or shorter than 32 bytes.
- `PAYMENT_WEBHOOK_SECRET` **is required** to verify `POST /api/payments/webhook` signatures. If blank, the webhook fails closed and rejects requests with HTTP `401`.
- **Keep `REDIS_PASSWORD` empty** when using the included [docker-compose.yml](docker-compose.yml): the local Redis container is started without `--requirepass`. Setting a non-empty `REDIS_PASSWORD` will cause backend Redis connections to fail against the default Compose stack.
- Keep `EVAL_ENABLED=false` outside automated evaluator testing.
- External AI support is disabled by default (`SUPPORT_AI_ENABLED=false`); no AI API credentials are required to start or use support.
- The backend automatically loads only `../.env` (via `spring.config.import: optional:file:../.env[.properties]` in `backend/src/main/resources/application.yml`). Do not place secrets in `backend/.env` expecting it to be loaded automatically.

### 2. Start infrastructure services (PostgreSQL + PostGIS, Redis, RabbitMQ)

```powershell
docker compose up -d
docker compose ps
```

To stop infrastructure services:

```powershell
docker compose down
```

### 3. Run the backend (Spring Boot)

Flyway migrations `V1`–`V7` run automatically at startup (`validate-on-migrate: true`, `ddl-auto: none`).

```powershell
Set-Location backend
mvn spring-boot:run
```

If `JAVA_HOME` is not pointing to JDK 17 in your shell:

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-17"
mvn spring-boot:run
```

### 4. Run the frontend (React + Vite)

Open a second PowerShell terminal at the `Tomato-Live` root folder:

```powershell
Set-Location frontend
npm install
npm run dev
```

## Live Production Deployment

- **Production URL:** `https://tomato-live-demo.duckdns.org/`
- **API Health:** `https://tomato-live-demo.duckdns.org/api/health`
- **Actuator Health:** `https://tomato-live-demo.duckdns.org/actuator/health`
- **OpenAPI / Swagger UI:** `https://tomato-live-demo.duckdns.org/docs`
- **OpenAPI JSON:** `https://tomato-live-demo.duckdns.org/v3/api-docs`

## Local URLs

| Service | URL |
| --- | --- |
| Frontend (Vite dev server) | http://localhost:5173 |
| Backend API Health Check | http://localhost:8080/api/health |
| Actuator Health Check | http://localhost:8080/actuator/health |
| Swagger UI (OpenAPI docs) | http://localhost:8080/docs |
| OpenAPI JSON spec | http://localhost:8080/v3/api-docs |
| RabbitMQ Management Dashboard | http://localhost:15672 |

## Frontend Routes

| Route | Purpose |
| --- | --- |
| `/` | Operational dashboard with connectivity status, honest KPI states, and recent-orders summary |
| `/login` | Sign-in page reusing `LoginForm`; redirects back to the intended destination or `/` |
| `/register` | Public registration page for `CUSTOMER`, `RESTAURANT`, and `RIDER` (`ADMIN` excluded); displays the actual role returned by `response.data.role` |
| `/orders` | Restaurant dropdown selector (`GET /api/restaurants`) for order placement, order lookup by UUID, status transitions, and dispatch retry controls (no Cancel Order button yet) |
| `/tracking` | Live tracking lookup hub redirecting to `/orders/:orderId/track` |
| `/orders/:orderId/track` | Live customer/admin order tracking page with SSE updates, ETA phases, progress timeline, and Leaflet OpenStreetMap view |
| `/riders` | Rider operations page with automatic 5-second GPS heartbeat (`useRiderHeartbeat`), manual GPS ping fallback, and automatic 5-second pending offer polling |
| `/support` | Customer/admin support chat backed by `POST /api/support/ask` |

- JWT authentication uses `AuthContext` (`window.sessionStorage` key `tomato_live_auth`), attaches `Authorization: Bearer <token>` on API and SSE `fetch()` calls, and **never** places JWTs in URL query parameters.
- The browser `EventSource` API is intentionally **not** used because it cannot send custom `Authorization` headers; tracking uses `fetch()` with `ReadableStream` SSE parsing, `AbortController` cleanup, and bounded exponential-backoff reconnects.

## Build & Test Commands (PowerShell)

### Backend

```powershell
Set-Location backend
mvn test
mvn package
```

### Frontend

```powershell
Set-Location frontend
npm test
npm run build
```

### Verified Test Results (27 December 2026)

| Suite | Command | Result |
| --- | --- | --- |
| Backend (JUnit 5 + Spring Boot slice/unit/integration tests) | `mvn -f backend\pom.xml test` | **374 tests run, 0 failures, 0 errors, 0 skipped — `BUILD SUCCESS`** |
| Frontend (Vitest + React Testing Library) | `npm --prefix frontend test` | **14 test files passed, 109 tests passed, 0 failed** |
| Frontend production bundle | `npm --prefix frontend run build` | **`vite build` succeeded in 4.33s** (`dist/assets/index-CUUnfdv2.js 637.65 kB`, existing `>500 kB` chunk-size warning remains) |
| G2 local smoke simulation (`5` riders, `5` orders, `capacity=2`) | `node scripts/simulate-load.mjs --riders 5 --orders 5 --rider-capacity 2` | **Previously verified user run: 5/5 assigned, 0 duplicates, 0 capacity violations, 5/5 duplicate-accept probes rejected** (`889 ms` avg / `880 ms` P50 / `907 ms` P95, `0` failed, `4.22 s`) |
| G2 local load simulation (`100` moving riders, `200` orders, `capacity=3`) | `node scripts/simulate-load.mjs --riders 100 --orders 200 --rider-capacity 3` | **200/200 assigned, 0 duplicates, 0 capacity violations** (Run 2: `16.26s` avg / `32.82s` p95; Run 3 post-batching: `8.18s` avg / `9.33s` p95) |
| Live order cancellation (`POST /api/orders/{id}/cancel`) | `backend\test-order-cancellation.ps1` | **Previously verified locally** — 1st call returned HTTP `200` (`CANCELLED`), 2nd call returned HTTP `200` (`alreadyCancelled: true`) |

> Note: External LLM HTTP calls are tested using mocked HTTP clients only; live calls to an external AI provider have not been verified in this environment. Testcontainers is not configured in `backend/pom.xml`.

## Production API Endpoints

> The temporary development endpoint `GET /api/test/protected` (`JwtTestController`) has been removed. All production endpoints below enforce JWT authentication, role-based access control, and ownership checks (except public auth, health, OpenAPI docs, HMAC-signed payment webhooks, and the conditional evaluator hook).

| Method | Path | Access | Notes |
| --- | --- | --- | --- |
| `GET` | `/api/health` | Public | Application liveness check |
| `GET` | `/actuator/health` | Public | Infrastructure health check (details hidden unless `ACTUATOR_HEALTH_DETAILS` is changed) |
| `POST` | `/api/auth/register` | Public | Registers a `CUSTOMER`, `RESTAURANT`, or `RIDER` account (`ADMIN` rejected with `400`), initializes a `RiderDispatchProfile` for `RIDER`, and returns JWT + persisted `role` |
| `POST` | `/api/auth/login` | Public | Authenticates user and returns JWT (`accessToken`) |
| `POST` | `/api/orders` | `CUSTOMER` | Creates an order (`PLACED`, `payment_status=PENDING`). Requires `Idempotency-Key` header. Response includes `id` & `total` aliases plus `orderId`, `totalAmount`, `status`, `paymentStatus`, and `assignedRiderId`. |
| `GET` | `/api/orders/{id}` | Owning `CUSTOMER`, owning `RESTAURANT`, assigned `RIDER`, `ADMIN` | Returns order details including `id`/`orderId`, `total`/`totalAmount`, `status`, `paymentStatus`, and `assignedRiderId`. |
| `POST` | `/api/orders/{id}/status` | `RESTAURANT`, `RIDER` | Transitions order status with optimistic locking (`@Version`) and payment-first enforcement |
| `POST` | `/api/orders/{id}/dispatch` | Owning `RESTAURANT`, `ADMIN` | Re-publishes `OrderReadyEvent` for an unassigned `READY` order (`202 Accepted`) |
| `POST` | `/api/orders/{id}/cancel` | Owning `CUSTOMER`, owning `RESTAURANT`, `ADMIN` | Idempotent cancellation (`RIDER` forbidden). Expires `PENDING` offers, releases assigned rider capacity once, and moves `PAID` orders to `REFUND_PENDING` (no automatic refund). |
| `GET` | `/api/orders/{id}/track` | Owning `CUSTOMER`, `ADMIN` | SSE stream (`text/event-stream;charset=UTF-8`) with initial snapshot, status/rider/ETA updates, and offline events |
| `POST` | `/api/riders/{id}/location` | `RIDER` (own ID only) | Updates Redis GEO coordinates and refreshes 60-second online TTL |
| `GET` | `/api/riders/{id}/offers` | `RIDER` (own ID only) | Lists active pending dispatch offers (`{"offers":[{"offer_id":"...","order_id":"..."}]}`) |
| `POST` | `/api/riders/{id}/offers/{offerId}/accept` | `RIDER` (own offer only) | Atomically accepts offer, reserves rider capacity, and assigns order |
| `POST` | `/api/riders/{id}/offers/{offerId}/reject` | `RIDER` (own offer only) | Rejects offer and queues fallback dispatch to the next eligible rider |
| `GET` | `/api/restaurants` | `CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN` | Lists restaurants with safe summary fields (`id`, `name`, `locationConfigured`, `latitude`, `longitude`) — no emails, passwords, or roles |
| `PUT` | `/api/restaurants/{id}/location` | `RESTAURANT` (own ID only) | Creates or updates restaurant pickup coordinates used for dispatch and ETA |
| `POST` | `/api/payments/webhook` | Public (HMAC-SHA256 required) | Verifies `X-Signature` over raw body; records event idempotently; accepts paid orders |
| `POST` | `/api/support/ask` | `CUSTOMER`, `ADMIN` | Hybrid AI/deterministic order support with delay classification and read-only tools |

## Conditional Evaluator Endpoint (`EVAL_ENABLED=true` Only)

> **Security warning:** `EVAL_ENABLED` defaults to `false`. Keep `EVAL_ENABLED=false` in all normal, staging, and production environments. When disabled, `EvalActorsController` and `EvalActorsServiceImpl` are **not** registered in the Spring context, unauthenticated `POST /api/eval/actors` returns `401`, and authenticated requests return `404`. When enabled, **only** `POST /api/eval/actors` is unauthenticated; all other routes keep their normal security rules.

| Method | Path | Access | Notes |
| --- | --- | --- | --- |
| `POST` | `/api/eval/actors` | Public *only when `EVAL_ENABLED=true`* | Provisions isolated test riders, restaurants, and customers with BCrypt-hashed random passwords, signed JWTs, dispatch capacity, online Redis rider locations (60s TTL), and restaurant coordinates |

**Request:**

```json
{
  "riders": 2,
  "restaurants": 1,
  "customers": 1,
  "near": {
    "lat": 28.6315,
    "lng": 77.2167
  },
  "rider_capacity": 2
}
```

- Counts must be `0..50` per role.
- `near.lat` must be `-90..90` and `near.lng` must be `-180..180`.
- `rider_capacity` is optional (default `1`, range `1..20`).

**Response (`200 OK`):**

```json
{
  "riders": [
    { "id": "<uuid>", "token": "<jwt>", "capacity": 2 }
  ],
  "restaurants": [
    { "id": "<uuid>", "token": "<jwt>" }
  ],
  "customers": [
    { "id": "<uuid>", "token": "<jwt>" }
  ]
}
```

- Passwords, JWTs, and secrets are never logged.
- Partial failures roll back PostgreSQL rows (`@Transactional`) and clean up Redis keys written for seeded riders (including when a failure occurs after `GEOADD` and before `SET` finishes).
- Because rider last-seen keys expire after 60 seconds, automated evaluators must either dispatch within 60 seconds or send rider heartbeats via `POST /api/riders/{id}/location`.

## Authentication, Authorization & Ownership

- Stateless JWT Bearer authentication (`SessionCreationPolicy.STATELESS`); missing or invalid JWTs return `401 Unauthorized`.
- Roles: `CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`.
- Public registration (`POST /api/auth/register`) allows `CUSTOMER`, `RESTAURANT`, and `RIDER` only; `ADMIN` and invalid roles are rejected with `400 Bad Request`. Registering a `RIDER` automatically creates a `rider_dispatch_profiles` row in the same transaction using `DISPATCH_DEFAULT_RIDER_CAPACITY`. There is no automatic admin seeding mechanism.
- Ownership checks prevent cross-tenant access:
  - Customers can view, cancel (`PLACED` only), track (`GET /api/orders/{id}/track`), and ask support about (`POST /api/support/ask`) only their own orders (`ADMIN` may access any order and must supply `orderId` explicitly to `/api/support/ask`).
  - Riders can update only their own location and view/accept/reject only their own offers. They cannot cancel orders (`403 Forbidden`).
  - Restaurants can update only their own pickup location and dispatch/accept/ready/cancel (when unassigned) only their own orders.
- Identity is always derived from the authenticated JWT (`CustomUserDetails`), never from request body fields like `customerId`, `userId`, or `role`.

## Order Lifecycle & Payment-First Acceptance

| From | To | Allowed Actor / Trigger |
| --- | --- | --- |
| `PLACED` | `ACCEPTED` | Owning `RESTAURANT` (**only when `payment_status = PAID`**) **or** verified `payment.succeeded` webhook |
| `ACCEPTED` | `READY` | Owning `RESTAURANT` |
| `READY` | `PICKED_UP` | Assigned `RIDER` |
| `PICKED_UP` | `DELIVERED` | Assigned `RIDER` (atomically decrements `active_order_count`) |

- Unpaid `PLACED → ACCEPTED` transitions via `POST /api/orders/{id}/status` are rejected.
- `CUSTOMER` and `ADMIN` cannot update order status directly via `POST /api/orders/{id}/status` (`403 Forbidden`).
- Invalid transitions, backwards transitions, or updates to `DELIVERED` / `CANCELLED` orders return `409 Conflict`.
- Concurrent status updates trigger optimistic-locking conflict detection (`409 Conflict`).

### Order Cancellation (`POST /api/orders/{id}/cancel`)

Optional request body: `{ "reason": "..." }` (max 500 characters). Identity and role always come from the authenticated JWT.

| Role | Allowed Statuses | Additional Rules |
| --- | --- | --- |
| `CUSTOMER` | `PLACED` | Own orders only |
| `RESTAURANT` | `PLACED`, `ACCEPTED`, `READY` | Own orders only, and only when `assigned_rider_id IS NULL` |
| `ADMIN` | Any non-`DELIVERED` | May cancel assigned `PICKED_UP` orders |
| `RIDER` | None | Always `403 Forbidden` |

- **Idempotency**: repeating cancellation on an already-`CANCELLED` order returns HTTP `200` with `alreadyCancelled: true`, `expiredOfferCount: 0`, and `capacityReleased: false`, without emitting duplicate events or decrementing rider capacity twice.
- **Offer expiration & capacity release**: locks `PENDING` `rider_offers` ordered by ID first and then locks `orders` (`SELECT ... FOR UPDATE`), matching `DispatchServiceImpl.acceptOffer`. Pending offers become `EXPIRED` with UTC `respondedAt`. If a rider was assigned, `active_order_count` is atomically decremented once and `RiderCapacityReleasedEvent` triggers redispatch after commit.
- **`REFUND_PENDING` (no automated refund)**: cancelling an already-`PAID` order transitions `payment_status` from `PAID` to `REFUND_PENDING` (`refundRequired: true`) with an explicit message that the refund has **not** been completed. No payment provider refund API is called automatically.
- **Late payment webhooks**: `PaymentWebhookServiceImpl` checks `orders.status == CANCELLED` under `SELECT ... FOR UPDATE` and records late `payment.succeeded` webhooks as `IGNORED` without reopening or accepting the cancelled order.
- **SSE cleanup**: publishes `OrderStatusChangedEvent(CANCELLED)` inside the transaction so `AFTER_COMMIT` notifies and closes active SSE tracking streams.

## Rider Location & Automatic Dispatch (M3 / M4)

- **Rider location (`POST /api/riders/{id}/location`)**:
  - Expected update interval: approximately every **5 seconds**.
  - `tomato:riders:locations` — Redis GEO set storing latest `(longitude, latitude)` with **no TTL**.
  - `tomato:riders:last-seen:<riderUuid>` — epoch-millisecond timestamp with a **60-second TTL**.
  - Riders are considered **online** while `last-seen` is present and within 60 seconds. Expired riders are excluded from dispatch and lazily pruned during `findNearbyOnlineRiders()`.
- **Dispatch (`OrderReadyEvent` via RabbitMQ)**:
  - Transitioning to `READY` commits the DB change and publishes `OrderReadyEvent` after commit to `tomato.dispatch.exchange` → `tomato.dispatch.order-ready.queue` (dead-letter queue: `tomato.dispatch.order-ready.dlq`).
  - Candidates within `DISPATCH_SEARCH_RADIUS_KM` (default `5.0` km, max `DISPATCH_MAX_CANDIDATES` default `100`) are filtered (online via batched Redis `multiGet`, not previously offered this order, `active_order_count < max_capacity`) and ranked by distance using batched profile and grouped pending-offer queries.
  - Offers expire after `DISPATCH_OFFER_EXPIRY_SECONDS` (default `30` seconds). `OfferExpiryScheduler` sweeps every `DISPATCH_EXPIRY_SWEEP_INTERVAL_MS` (default `5000` ms).
  - Accepting an offer atomically checks expiry, locks `rider_offers` and `orders` (`SELECT ... FOR UPDATE`), reserves capacity via conditional SQL `UPDATE`, marks the offer `ACCEPTED`, and assigns `orders.assigned_rider_id`.
  - Rejecting or expiring an offer publishes a fallback `OrderReadyEvent` for the next eligible rider.
- **Automatic Redispatch (Periodic Sweeper + Capacity Release)**:
  - `UnassignedOrderRedispatchScheduler` periodically queries bounded batches of unassigned `READY` orders with no active `PENDING` offer (`DISPATCH_REDISPATCH_INTERVAL_MS`, default `15000` ms; `DISPATCH_REDISPATCH_BATCH_SIZE`, default `50`; per-order in-memory cooldown `DISPATCH_REDISPATCH_COOLDOWN_SECONDS`, default `15` s).
  - `CapacityReleaseRedispatchListener` triggers bounded redispatch (`DISPATCH_CAPACITY_RELEASE_BATCH_SIZE`, default `20`, bypassing per-order cooldown) **after commit** when an order reaches `DELIVERED` or when cancelling an assigned order publishes `RiderCapacityReleasedEvent`.
  - Both paths delegate to `DispatchServiceImpl.processOrderReady()` as the single assignment authority and swallow broker exceptions so delivery/cancellation commits are never rolled back.
- **Frontend Rider Operations (`/riders`)**:
  - `useRiderHeartbeat` automatically posts `POST /api/riders/{id}/location` every 5 seconds while sharing is enabled (stopping cleanly on Stop, sign-out, user change, or unmount, with overlap prevention and geolocation error handling).
  - Pending dispatch offers are automatically polled every 5 seconds via `GET /api/riders/{id}/offers` with overlap prevention and unmount cleanup.

## Live Order Tracking & ETA (M5)

- **Endpoint**: `GET /api/orders/{id}/track` (`CUSTOMER` owning the order or `ADMIN`).
- **Headers**: `Content-Type: text/event-stream;charset=UTF-8`, `Cache-Control: no-cache`, `X-Accel-Buffering: no`.
- **Auth**: `Authorization: Bearer <token>` header only. Query-parameter tokens are rejected.
- **SSE Event Names**: `snapshot`, `order-status`, `rider-assigned`, `rider-location`, `rider-offline`.
- **Lifecycle**:
  - Loads initial snapshot without holding a database transaction open across the SSE stream.
  - Out-of-order GPS events with older timestamps are ignored.
  - Heartbeats keep long-lived connections open (`TRACKING_HEARTBEAT_INTERVAL_MS`, default `15000` ms).
  - Offline detection runs every `TRACKING_OFFLINE_CHECK_INTERVAL_MS` (default `10000` ms) and emits a single `rider-offline` event per online → offline transition.
  - Stream timeout defaults to `TRACKING_SSE_TIMEOUT_MS` (`1800000` ms / 30 min). Streams close after `DELIVERED` or `CANCELLED`.
- **ETA Calculation** (Haversine straight-line distance × road factor, configurable):
  - Defaults: road factor `1.3`, average speed `25.0 km/h`, pickup buffer `2 min`, arrival threshold `0.1 km`.
  - Phases: `PREPARING` (`etaMinutes: null`), `AWAITING_RIDER` (`null`), `TO_PICKUP` (rider → restaurant + restaurant → destination + pickup buffer), `TO_DESTINATION` (rider → destination), `RIDER_OFFLINE` (`null`, never uses stale coordinates), `COMPLETED` (`0`), `CANCELLED` (`null`).

## Payment Webhook Integration (M6)

- **Endpoint**: `POST /api/payments/webhook` (public route, mandatory HMAC-SHA256 verification).
- **Signature header**: `X-Signature: t=<unix_seconds>,v1=<hex_hmac_sha256>`
- **Signed payload**: exact UTF-8 bytes of `<timestamp>.<raw_request_body>` using `PAYMENT_WEBHOOK_SECRET`. Verification runs **before** JSON parsing using constant-time `MessageDigest.isEqual`.
- **Replay protection**: timestamps outside `±PAYMENT_WEBHOOK_TOLERANCE_SECONDS` (default `300` seconds) are rejected with HTTP `401`.
- **Payload**:

```json
{
  "id": "evt_unique_id",
  "type": "payment.succeeded",
  "data": {
    "order_id": "<order-uuid>",
    "amount": 299
  }
}
```

- **Idempotency & atomicity**: `payment_webhook_events.event_id` has a DB `UNIQUE` constraint. Duplicate valid events return HTTP `200` without re-processing. On a valid `payment.succeeded`, the service locks the order (`SELECT ... FOR UPDATE`), verifies amount with `BigDecimal.compareTo()`, sets `payment_status = PAID`, transitions `PLACED → ACCEPTED`, publishes `OrderStatusChangedEvent` (delivered to SSE after commit), and marks the webhook `PROCESSED`.
- **Error mapping**: invalid/missing/stale signature → `401`, malformed payload → `400`, amount mismatch → `409`, unknown order → `404`. Unsupported signed event types are recorded as `IGNORED`.
- **Local PowerShell helper scripts** (run manually from repo root when backend is running):
  - `backend\test-payment-webhook.ps1 -OrderId <uuid> -Amount <decimal> [-EventId <id>]` — reads `PAYMENT_WEBHOOK_SECRET` from root `.env`, signs raw JSON with the supplied order amount, never prints the secret or signature.
  - `backend\test-invalid-payment-webhook.ps1 -OrderId <uuid>` — sends a deliberately invalid signature to verify HTTP `401` rejection.
  - `backend\test-order-cancellation.ps1 [-OrderId <uuid>] [-Email <email>] [-Reason <text>]` — prompts securely via `Read-Host -AsSecureString`, verifies ownership/`PLACED`/`PENDING`, calls `POST /api/orders/{id}/cancel` twice to check idempotency, prints safe fields only, and runs read-only PostgreSQL post-verification.

## AI-Powered Customer Support (M7)

- **Endpoint**: `POST /api/support/ask` (`CUSTOMER` or `ADMIN`).
- **Request**: `{ "orderId": "<optional-uuid>", "question": "Where is my order?" }` (`question` required, max 500 chars; `orderId` optional for `CUSTOMER` — selects latest order — and **required** for `ADMIN`).
- **Read-only diagnostic tools** (executed only after ownership/admin authorization):
  - `get_order_tracking_snapshot`
  - `get_order_payment_status`
  - `get_order_dispatch_attempts`
  - `check_nearby_online_riders` (strictly read-only — never prunes Redis GEO entries)
- **Deterministic delay classification (`DelayReason`)**:
  `PAYMENT_PENDING`, `KITCHEN_PREP_DELAY`, `MISSING_RESTAURANT_LOCATION`, `NO_NEARBY_RIDERS`, `OFFER_EXPIRED_OR_REJECTED`, `DISPATCH_IN_PROGRESS`, `RIDER_OFFLINE`, `RIDER_EN_ROUTE_TO_PICKUP_DELAY`, `DELIVERY_IN_PROGRESS_DELAY`, `ORDER_CANCELLED`, `ORDER_DELIVERED`, `ON_TRACK`, `UNKNOWN`.
- **Hybrid answer generation**:
  - `DeterministicSupportAnswerGenerator` is always active and never invents status, ETA, or location.
  - `ExternalLlmSupportAnswerGenerator` activates **only** when `SUPPORT_AI_ENABLED=true` with valid `SUPPORT_AI_API_URL`, `SUPPORT_AI_API_KEY`, and `SUPPORT_AI_MODEL`. Only sanitized non-PII diagnostic facts and the question are sent (no DB access, no JWTs, no customer PII).
  - Any timeout, HTTP `429`, HTTP `5xx`, malformed JSON, blank response, or oversized response safely falls back to the deterministic generator (`answerSource: "DETERMINISTIC"` vs `"LLM"`).

## Environment Variables

All required variables are listed in [.env.example](.env.example). Optional tuned defaults in `backend/src/main/resources/application.yml` include:
- **Dispatch**: `DISPATCH_SEARCH_RADIUS_KM` (`5.0`), `DISPATCH_MAX_CANDIDATES` (`100`), `DISPATCH_OFFER_EXPIRY_SECONDS` (`30`), `DISPATCH_DEFAULT_RIDER_CAPACITY` (`1`), `DISPATCH_EXPIRY_SWEEP_INTERVAL_MS` (`5000`), `DISPATCH_REDISPATCH_INTERVAL_MS` (`15000`), `DISPATCH_REDISPATCH_COOLDOWN_SECONDS` (`15`), `DISPATCH_REDISPATCH_BATCH_SIZE` (`50`), `DISPATCH_CAPACITY_RELEASE_BATCH_SIZE` (`20`).
- **Tracking / ETA**: `TRACKING_ETA_ROAD_FACTOR` (`1.3`), `TRACKING_ETA_AVERAGE_SPEED_KMH` (`25.0`), `TRACKING_ETA_PICKUP_BUFFER_MINUTES` (`2`), `TRACKING_ETA_ARRIVAL_THRESHOLD_KM` (`0.1`), `TRACKING_SSE_TIMEOUT_MS` (`1800000`), `TRACKING_HEARTBEAT_INTERVAL_MS` (`15000`), `TRACKING_OFFLINE_CHECK_INTERVAL_MS` (`10000`).
- **Support**: `SUPPORT_AI_ENABLED` (`false`), `SUPPORT_AI_API_URL`, `SUPPORT_AI_API_KEY`, `SUPPORT_AI_MODEL`, `SUPPORT_AI_TIMEOUT_MS` (`5000`), `SUPPORT_KITCHEN_PREP_DELAY_MINUTES` (`20`), `SUPPORT_DISPATCH_WAIT_DELAY_MINUTES` (`5`), `SUPPORT_PICKUP_DELAY_MINUTES` (`10`), `SUPPORT_DELIVERY_DELAY_MINUTES` (`30`).
- **Actuator**: `ACTUATOR_HEALTH_DETAILS` (`never`).

## Load & Concurrency Simulation (G2)

Reproducible local load simulator (safety-guarded against running on production):

```powershell
# Quick smoke simulation (5 riders, 5 orders, capacity 2)
node scripts/simulate-load.mjs --riders 5 --orders 5 --rider-capacity 2

# Full G2 local load simulation (100 moving riders, 200 orders, capacity 3)
node scripts/simulate-load.mjs --riders 100 --orders 200 --rider-capacity 3
```

**Recorded local simulation results:**

| Run | Assigned | Duplicates | Capacity Violations | Duplicate-Accept Probes Rejected | Latency (Avg / P50 / P95) | Failed Requests | Duration |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 5 riders, 5 orders, capacity 2 *(previous user-verified run)* | 5/5 | 0 | 0 | 5/5 | 889 ms / 880 ms / 907 ms | 0 | 4.22 s |
| 100 riders, 200 orders, capacity 3 *(Run 3, post-batching)* | 200/200 | 0 | 0 | — | 8.18 s / — / 9.33 s | 0 | — |
| 100 riders, 200 orders, capacity 3 *(Run 2, pre-batching)* | 200/200 | 0 | 0 | 10/10 | 16.26 s / 14.17 s / 32.82 s | 0 | 62.56 s |

Seeds moving riders (in batches of ≤50 per `POST /api/eval/actors`), creates orders, confirms payment via HMAC-SHA256 webhooks, transitions orders to `READY`, updates rider locations every 5s, accepts offers (including concurrent duplicate-accept probes), and outputs JSON metrics for assignments, duplicates, capacity violations, failed requests, and dispatch latency.

> Note: Passing local 5-order and 200-order simulations validate dispatch correctness under burst load; they do **not** benchmark 50,000 orders/day production capacity.

## Deployment Considerations

Production runs at `https://tomato-live-demo.duckdns.org/` (Spring Boot on Amazon Linux 2023 behind Nginx TLS). When deploying updates:
1. Build artifacts with `mvn -f backend\pom.xml clean package` and `npm run build` in `frontend/`.
2. Provide production secrets via environment variables or a secret manager: strong `JWT_SECRET` (≥32 bytes), `PAYMENT_WEBHOOK_SECRET` (must match the evaluator-required signing secret when evaluated), DB/Redis/RabbitMQ credentials, and exact `CORS_ALLOWED_ORIGINS=https://tomato-live-demo.duckdns.org`.
3. Keep `EVAL_ENABLED=false` outside automated evaluator runs (enable temporarily only for evaluation, then disable again) and `ACTUATOR_HEALTH_DETAILS=never`.
4. Ensure Redis authentication matches `REDIS_PASSWORD` if enabled in production.
5. Configure reverse proxies (e.g., Nginx) to disable response buffering for `GET /api/orders/{id}/track` (honoring `X-Accel-Buffering: no`) and allow long-lived SSE read timeouts.
6. Set `VITE_API_BASE_URL` at frontend build time to the deployed backend origin (or leave empty when served behind a same-origin Nginx reverse proxy).
7. Run the backend as a **single instance** unless `OrderTrackingHub` is replaced/backed by a distributed pub/sub fan-out layer (e.g., Redis Pub/Sub).

## Known Limitations

- **Single-instance SSE hub**: `OrderTrackingHub` stores active emitters in process memory; horizontal scaling requires external event fan-out (e.g., Redis Pub/Sub).
- **In-memory redispatch cooldown**: `lastRedispatchAttemptByOrder` in `DispatchServiceImpl` is stored in a per-JVM `ConcurrentHashMap`; it resets on restart and is not shared across multiple instances (DB locks and partial unique indexes still prevent duplicate offers/assignments).
- **No automated refund provider integration**: cancelling a `PAID` order sets `payment_status = REFUND_PENDING` only; actual refund execution requires manual or future provider processing.
- **No TTL on Redis GEO set**: `tomato:riders:locations` members persist after the 60-second `last-seen` key expires until lazily pruned by `findNearbyOnlineRiders()`. (Search over-fetches past stale entries so expired riders cannot crowd out online riders.)
- **No automated admin provisioning**: public registration allows `CUSTOMER`, `RESTAURANT`, and `RIDER` only; local `ADMIN` accounts require manual BCrypt password hashing and database insertion.
- **No `GET /api/orders` list endpoint or Cancel Order UI button**: order placement uses the restaurant dropdown (`GET /api/restaurants`), while order lookup still relies on client-side recent-order history or order UUID entry, and cancellation is currently exposed only via the REST API.
- **No live LLM verification**: external LLM integration is disabled by default and covered only by mocked HTTP tests.
- **No Testcontainers or CI workflow**: backend unit/slice tests use Spring Boot slices, Mockito, and in-memory concurrency simulation (end-to-end DB/Redis/RabbitMQ behavior is verified locally via Docker Compose + `scripts/simulate-load.mjs`); no `Dockerfile` or CI workflow is currently configured.
- **Optional bonus features not implemented**: 2-order route batching, surge-aware assignment, and rate limiting were intentionally deferred to prioritize mandatory requirement stability and deadline safety.
- **`EVAL_ENABLED` cleanup reminder**: keep `EVAL_ENABLED=false` outside automated evaluator runs (disable it in production and local `.env` after Round 2 evaluation concludes).
- **Single RabbitMQ dispatch consumer by default**: `DISPATCH_LISTENER_CONCURRENCY` defaults to `1` (`max-concurrency: 1`) with bounded retries (`3` attempts) and DLQ routing. Horizontal scaling or multi-consumer tuning should be load-tested before raising concurrency.
