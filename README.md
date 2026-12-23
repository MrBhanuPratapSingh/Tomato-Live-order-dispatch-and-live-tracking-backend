# Tomato Live

Order Dispatch and Live Tracking platform built as a **modular monolith** with Java 17, Spring Boot 3.4, React 19 + Vite, Leaflet, PostgreSQL 16/PostGIS, Redis 7, and RabbitMQ 3.13.

> **Current status: M1–M8 implemented (local & automated test verified)**
> - **M1 / M2 — Auth & Order Management**: JWT authentication, RBAC, idempotent order creation, role-checked status transitions with optimistic locking (`@Version`).
> - **M3 — Rider Location**: Redis GEO live coordinates with a 60-second last-seen online TTL (no PostgreSQL GPS history).
> - **M4 — Automatic Rider Dispatch**: RabbitMQ `OrderReadyEvent` dispatch, expiring `rider_offers`, reject/expiry fallback, and PostgreSQL atomic capacity/assignment locking.
> - **M5 — Live Order Tracking & ETA**: Authenticated SSE stream (`GET /api/orders/{id}/track`) backed by an in-process tracking hub, Haversine ETA calculator, and React + Leaflet customer tracking UI.
> - **M6 — Payment Webhook Integration**: Payment-first acceptance rule (`PLACED → ACCEPTED` requires `PAID`), HMAC-SHA256 `X-Signature` verification over the raw request body, timestamp replay protection, and database-backed webhook idempotency.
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
│   │   └── db/migration/     # Flyway migrations V1–V6
│   ├── test-payment-webhook.ps1
│   └── test-invalid-payment-webhook.ps1
├── frontend/                 # React 19 + Vite 6 + Tailwind CSS 4 + React Router 7 + Leaflet + Axios + Vitest
├── docker-compose.yml        # PostgreSQL 16 (PostGIS), Redis 7, RabbitMQ 3.13
├── .env.example              # Root environment variable template
├── README.md
└── ARCHITECTURE.md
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

Flyway migrations `V1`–`V6` run automatically at startup (`validate-on-migrate: true`, `ddl-auto: none`).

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
| `/` | Home page with connectivity status and an order tracking lookup form |
| `/login` | Sign-in page reusing `LoginForm`; redirects back to the intended tracking route or `/` |
| `/orders/:orderId/track` | Live customer/admin order tracking page with SSE updates, ETA phases, progress timeline, and Leaflet OpenStreetMap view |

- JWT authentication uses `AuthContext`, attaches `Authorization: Bearer <token>` on API and SSE `fetch()` calls, and **never** places JWTs in URL query parameters.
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

### Verified Test Results (24 December 2026)

| Suite | Command | Result |
| --- | --- | --- |
| Backend (JUnit 5 + Spring Boot slice/unit/integration tests) | `mvn -f backend\pom.xml package` | **323 tests run, 0 failures, 0 errors, 0 skipped — `BUILD SUCCESS`** |
| Frontend (Vitest + React Testing Library) | `npm test` (in `frontend/`) | **20 tests run, 20 passed** *(verified during M5 frontend completion; not re-run during doc update)* |
| Frontend production bundle | `npm run build` (in `frontend/`) | **`vite build` succeeded** *(verified during M5 frontend completion)* |

> Note: External LLM HTTP calls are tested using mocked HTTP clients only; live calls to an external AI provider have not been verified in this environment. Testcontainers is not configured in `backend/pom.xml`.

## Production API Endpoints

| Method | Path | Access | Notes |
| --- | --- | --- | --- |
| `GET` | `/api/health` | Public | Application liveness check |
| `GET` | `/actuator/health` | Public | Infrastructure health check (details hidden unless `ACTUATOR_HEALTH_DETAILS` is changed) |
| `POST` | `/api/auth/register` | Public | Registers a `CUSTOMER` account and returns JWT |
| `POST` | `/api/auth/login` | Public | Authenticates user and returns JWT |
| `POST` | `/api/orders` | `CUSTOMER` | Creates an order (`PLACED`, `payment_status=PENDING`). Requires `Idempotency-Key` header. |
| `GET` | `/api/orders/{id}` | Owning `CUSTOMER`, owning `RESTAURANT`, assigned `RIDER`, `ADMIN` | Returns order details |
| `POST` | `/api/orders/{id}/status` | `RESTAURANT`, `RIDER` | Transitions order status with optimistic locking (`@Version`) and payment-first enforcement |
| `POST` | `/api/orders/{id}/dispatch` | Owning `RESTAURANT`, `ADMIN` | Re-publishes `OrderReadyEvent` for an unassigned `READY` order (`202 Accepted`) |
| `GET` | `/api/orders/{id}/track` | Owning `CUSTOMER`, `ADMIN` | SSE stream (`text/event-stream;charset=UTF-8`) with initial snapshot, status/rider/ETA updates, and offline events |
| `POST` | `/api/riders/{id}/location` | `RIDER` (own ID only) | Updates Redis GEO coordinates and refreshes 60-second online TTL |
| `GET` | `/api/riders/{id}/offers` | `RIDER` (own ID only) | Lists active pending dispatch offers (`{"offers":[{"offer_id":"...","order_id":"..."}]}`) |
| `POST` | `/api/riders/{id}/offers/{offerId}/accept` | `RIDER` (own offer only) | Atomically accepts offer, reserves rider capacity, and assigns order |
| `POST` | `/api/riders/{id}/offers/{offerId}/reject` | `RIDER` (own offer only) | Rejects offer and queues fallback dispatch to the next eligible rider |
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
- Public registration (`POST /api/auth/register`) creates `CUSTOMER` accounts only; there is no automatic admin seeding mechanism.
- Ownership checks prevent cross-tenant access:
  - Customers can track (`GET /api/orders/{id}/track`) and ask support about (`POST /api/support/ask`) only their own orders (`ADMIN` may access any order and must supply `orderId` explicitly to `/api/support/ask`).
  - Riders can update only their own location and view/accept/reject only their own offers.
  - Restaurants can update only their own pickup location and dispatch/accept/ready only their own orders.
- Identity is always derived from the authenticated JWT (`CustomUserDetails`), never from request body fields like `customerId`, `userId`, or `role`.

## Order Lifecycle & Payment-First Acceptance

| From | To | Allowed Actor / Trigger |
| --- | --- | --- |
| `PLACED` | `ACCEPTED` | Owning `RESTAURANT` (**only when `payment_status = PAID`**) **or** verified `payment.succeeded` webhook |
| `ACCEPTED` | `READY` | Owning `RESTAURANT` |
| `READY` | `PICKED_UP` | Assigned `RIDER` |
| `PICKED_UP` | `DELIVERED` | Assigned `RIDER` (atomically decrements `active_order_count`) |

- Unpaid `PLACED → ACCEPTED` transitions via `POST /api/orders/{id}/status` are rejected.
- `CUSTOMER` and `ADMIN` cannot update order status directly (`403 Forbidden`).
- Invalid transitions, backwards transitions, or updates to `DELIVERED` / `CANCELLED` orders return `409 Conflict`.
- Concurrent status updates trigger optimistic-locking conflict detection (`409 Conflict`).

## Rider Location & Automatic Dispatch (M3 / M4)

- **Rider location (`POST /api/riders/{id}/location`)**:
  - Expected update interval: approximately every **5 seconds**.
  - `tomato:riders:locations` — Redis GEO set storing latest `(longitude, latitude)` with **no TTL**.
  - `tomato:riders:last-seen:<riderUuid>` — epoch-millisecond timestamp with a **60-second TTL**.
  - Riders are considered **online** while `last-seen` is present and within 60 seconds. Expired riders are excluded from dispatch and lazily pruned during `findNearbyOnlineRiders()`.
- **Dispatch (`OrderReadyEvent` via RabbitMQ)**:
  - Transitioning to `READY` commits the DB change and publishes `OrderReadyEvent` after commit to `tomato.dispatch.exchange` → `tomato.dispatch.order-ready.queue` (dead-letter queue: `tomato.dispatch.order-ready.dlq`).
  - Candidates within `DISPATCH_SEARCH_RADIUS_KM` (default `5.0` km, max `DISPATCH_MAX_CANDIDATES` default `20`) are filtered (online, not previously offered this order, `active_order_count < max_capacity`) and ranked by distance.
  - Offers expire after `DISPATCH_OFFER_EXPIRY_SECONDS` (default `30` seconds). `OfferExpiryScheduler` sweeps every `DISPATCH_EXPIRY_SWEEP_INTERVAL_MS` (default `5000` ms).
  - Accepting an offer atomically checks expiry, locks `rider_offers` and `orders` (`SELECT ... FOR UPDATE`), reserves capacity via conditional SQL `UPDATE`, marks the offer `ACCEPTED`, and assigns `orders.assigned_rider_id`.
  - Rejecting or expiring an offer publishes a fallback `OrderReadyEvent` for the next eligible rider.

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
  - `backend\test-payment-webhook.ps1 -OrderId <uuid> [-EventId <id>]` — reads `PAYMENT_WEBHOOK_SECRET` from root `.env`, signs raw JSON, never prints the secret or signature.
  - `backend\test-invalid-payment-webhook.ps1 -OrderId <uuid>` — sends a deliberately invalid signature to verify HTTP `401` rejection.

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
- **Dispatch**: `DISPATCH_SEARCH_RADIUS_KM` (`5.0`), `DISPATCH_MAX_CANDIDATES` (`20`), `DISPATCH_OFFER_EXPIRY_SECONDS` (`30`), `DISPATCH_DEFAULT_RIDER_CAPACITY` (`1`), `DISPATCH_EXPIRY_SWEEP_INTERVAL_MS` (`5000`).
- **Tracking / ETA**: `TRACKING_ETA_ROAD_FACTOR` (`1.3`), `TRACKING_ETA_AVERAGE_SPEED_KMH` (`25.0`), `TRACKING_ETA_PICKUP_BUFFER_MINUTES` (`2`), `TRACKING_ETA_ARRIVAL_THRESHOLD_KM` (`0.1`), `TRACKING_SSE_TIMEOUT_MS` (`1800000`), `TRACKING_HEARTBEAT_INTERVAL_MS` (`15000`), `TRACKING_OFFLINE_CHECK_INTERVAL_MS` (`10000`).
- **Support**: `SUPPORT_AI_ENABLED` (`false`), `SUPPORT_AI_API_URL`, `SUPPORT_AI_API_KEY`, `SUPPORT_AI_MODEL`, `SUPPORT_AI_TIMEOUT_MS` (`5000`), `SUPPORT_KITCHEN_PREP_DELAY_MINUTES` (`20`), `SUPPORT_DISPATCH_WAIT_DELAY_MINUTES` (`5`), `SUPPORT_PICKUP_DELAY_MINUTES` (`10`), `SUPPORT_DELIVERY_DELAY_MINUTES` (`30`).
- **Actuator**: `ACTUATOR_HEALTH_DETAILS` (`never`).

## Deployment Considerations

No live deployment is configured or claimed in this repository. When deploying:
1. Build artifacts with `mvn -f backend\pom.xml clean package` and `npm run build` in `frontend/`.
2. Provide production secrets via environment variables or a secret manager: strong `JWT_SECRET` (≥32 bytes), `PAYMENT_WEBHOOK_SECRET`, DB/Redis/RabbitMQ credentials, and exact `CORS_ALLOWED_ORIGINS`.
3. Explicitly set `EVAL_ENABLED=false` and `ACTUATOR_HEALTH_DETAILS=never`.
4. Ensure Redis authentication matches `REDIS_PASSWORD` if enabled in production.
5. Configure reverse proxies (e.g., Nginx) to disable response buffering for `GET /api/orders/{id}/track` (honoring `X-Accel-Buffering: no`) and allow long-lived SSE read timeouts.
6. Set `VITE_API_BASE_URL` at frontend build time to the deployed backend origin.
7. Run the backend as a **single instance** unless `OrderTrackingHub` is replaced/backed by a distributed pub/sub fan-out layer (e.g., Redis Pub/Sub).

## Known Limitations

- **Single-instance SSE hub**: `OrderTrackingHub` stores active emitters in process memory; horizontal scaling requires external event fan-out.
- **No TTL on Redis GEO set**: `tomato:riders:locations` members persist after the 60-second `last-seen` key expires until lazily pruned by `findNearbyOnlineRiders()`.
- **No automated admin provisioning**: `POST /api/auth/register` creates `CUSTOMER` users only; local `ADMIN` accounts require manual BCrypt password hashing and database insertion.
- **No admin order-status override or customer cancellation endpoint**: cancellation rules remain separate and `ADMIN` cannot force status transitions via `POST /api/orders/{id}/status`.
- **No live LLM verification**: external LLM integration is disabled by default and covered only by mocked HTTP tests.
- **No Testcontainers**: backend tests use Spring Boot slices, Mockito, and in-memory simulation for concurrency tests.
