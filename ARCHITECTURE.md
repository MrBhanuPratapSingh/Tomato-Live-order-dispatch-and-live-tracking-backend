# Architecture — Tomato Live

## Overview

Tomato Live is implemented as a **single-instance modular monolith** using Java 17 and Spring Boot 3.4, paired with a React 19 + Vite frontend. Domains are isolated under `com.tomatolive.modules.*` while sharing transactional boundaries, security, and infrastructure wiring.

## High-Level Architecture Diagram

```mermaid
flowchart LR
    UI["React 19 + Vite Frontend<br/>(Router, Leaflet, Axios)"]
    UI -->|REST + Bearer JWT| API["Spring Boot 3.4 Backend<br/>Modular Monolith"]
    UI -->|SSE via fetch + ReadableStream<br/>Bearer JWT| SSE["OrderTrackingController<br/>OrderTrackingHub (in-memory)"]
    PAY["Payment Provider"] -->|POST /api/payments/webhook<br/>X-Signature HMAC-SHA256| API
    LLM["Optional External LLM<br/>(disabled by default)"] -.->|RestClient, sanitized facts| SUP["Support Module"]

    subgraph Backend["backend/ (com.tomatolive)"]
        SEC["security/ + SecurityConfig<br/>Stateless JWT & RBAC"]
        MOD["modules/: auth, order, rider,<br/>restaurant, dispatch, tracking,<br/>payment, support, eval (conditional)"]
        SSE
        SUP
    end

    API --> PG[("PostgreSQL 16 + PostGIS<br/>Flyway V1–V7")]
    API --> REDIS[("Redis 7<br/>GEO + 60s last-seen TTL")]
    API --> MQ[("RabbitMQ 3.13<br/>dispatch exchange + DLQ")]
```

## Component Responsibilities

| Component | Technology | Responsibility |
| --- | --- | --- |
| `frontend/` | React 19, Vite 6, Tailwind CSS 4, React Router 7, Leaflet 1.9 / React Leaflet 5, Axios, Vitest | Auth context (`/login`, `/register`), dashboard (`/`), orders (`/orders`), tracking hub (`/tracking`), live SSE + map tracking (`/orders/:orderId/track`), rider heartbeat & offer polling (`/riders`), AI support (`/support`). |
| `backend/` | Java 17, Spring Boot 3.4.5, Maven | Stateless REST API, SSE streaming, Flyway migrations, Spring Security JWT, RabbitMQ consumer, schedulers, OpenAPI (`/docs`). |
| PostgreSQL + PostGIS | `postgis/postgis:16-3.4` | Source of truth for users, orders, idempotency keys, rider capacity, dispatch offers, restaurant coordinates, and payment webhook events. |
| Redis | `redis:7-alpine` | Live rider coordinates (`GEO`) and 60-second online presence TTL via `StringRedisTemplate` (plus configured `RedisTemplate<String, Object>`). |
| RabbitMQ | `rabbitmq:3.13-management-alpine` | Asynchronous `OrderReadyEvent` dispatch queue with dead-letter exchange (`DLX`) and queue (`DLQ`). |

## Backend Package Structure

```text
backend/src/main/java/com/tomatolive/
├── TomatoLiveApplication.java
├── config/
│   ├── CorsConfig.java               # Origins loaded from CORS_ALLOWED_ORIGINS
│   ├── OpenApiConfig.java            # OpenAPI metadata; Swagger UI served at /docs
│   ├── RabbitMqConfig.java           # Dispatch exchange, queue, DLX/DLQ, JSON converter
│   ├── RedisConfig.java              # RedisTemplate configuration
│   └── SecurityConfig.java           # Stateless JWT, RBAC, ASYNC dispatch, webhook, conditional eval
├── common/
│   ├── controller/HealthController.java
│   ├── dto/                          # HealthResponse, ApiErrorResponse
│   └── exception/GlobalExceptionHandler.java
├── security/
│   ├── JwtService.java               # HS256 JWT generation & validation (≥32-byte secret)
│   ├── JwtAuthenticationFilter.java  # Bearer header filter
│   ├── CustomUserDetails.java
│   └── CustomUserDetailsService.java
└── modules/
    ├── auth/                         # Role-aware registration (CUSTOMER/RESTAURANT/RIDER), login, BCrypt
    ├── order/                        # Order lifecycle, idempotency keys, optimistic locking, cancellation
    ├── rider/                        # Redis GEO updates, single-location & read-only nearby queries
    ├── restaurant/                   # Restaurant pickup coordinates
    ├── dispatch/                     # RabbitMQ listener, offers, capacity locking, expiry & redispatch schedulers
    ├── tracking/                     # Events, ETA calculator, SSE hub, listeners, scheduler, controller
    ├── payment/                      # HMAC verifier, webhook event ledger, webhook service/controller
    ├── support/                      # Read-only tools, DelayReasonClassifier, deterministic + LLM generators
    └── eval/                         # Conditional POST /api/eval/actors (EVAL_ENABLED=true only)
```

## Database Schema & Relationships (Flyway V1–V7)

| Migration | Schema Changes |
| --- | --- |
| `V1__create_app_users_table.sql` | `app_users` (`UNIQUE email`, `role`, BCrypt `password`) |
| `V2__create_orders_table.sql` | `orders` (`customer_id`, `restaurant_id`, `status`, `@Version`, delivery coords) |
| `V3__create_order_idempotency_keys_table.sql` | `order_idempotency_keys` (`UNIQUE (customer_id, idempotency_key)`) |
| `V4__create_dispatch_tables.sql` | Adds `orders.assigned_rider_id`; creates `rider_dispatch_profiles` and `rider_offers` with partial unique indexes and capacity `CHECK` constraint |
| `V5__create_restaurant_locations_table.sql` | `restaurant_locations` (`restaurant_id` PK/FK, `latitude`, `longitude`) |
| `V6__add_payment_status_and_webhook_events.sql` | Adds `orders.payment_status` (`PENDING`/`PAID` default `PENDING`); creates `payment_webhook_events` (`UNIQUE event_id`, status `CHECK`, indexes) |
| `V7__add_refund_pending_payment_status.sql` | Expands `chk_orders_payment_status` to allow `PENDING`, `PAID`, and `REFUND_PENDING` (tracks pending refund action after cancelling a `PAID` order) |

```mermaid
erDiagram
    app_users ||--o{ orders : "customer_id"
    app_users ||--o{ orders : "restaurant_id"
    app_users ||--o{ orders : "assigned_rider_id"
    app_users ||--o{ order_idempotency_keys : "customer_id"
    orders ||--o| order_idempotency_keys : "order_id"
    app_users ||--o| rider_dispatch_profiles : "rider_id"
    orders ||--o{ rider_offers : "order_id"
    app_users ||--o{ rider_offers : "rider_id"
    app_users ||--o| restaurant_locations : "restaurant_id"
    orders ||--o{ payment_webhook_events : "order_id"
```

## Authentication & Authorization Boundaries

- **Stateless sessions** (`SessionCreationPolicy.STATELESS`); CSRF, HTTP Basic, and form login are disabled.
- Missing or invalid JWTs return **`401 Unauthorized`** via `HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)`.
- Public routes:
  - `/api/auth/register`, `/api/auth/login`
  - `/api/health`, `/actuator/health`, `/actuator/health/**`
  - `/docs`, `/docs/**`, `/swagger-ui.html`, `/swagger-ui/**`, `/v3/api-docs/**`
  - `POST /api/payments/webhook` — unauthenticated at Spring Security layer, **mandatorily** authenticated by HMAC-SHA256 `X-Signature` verification before parsing.
  - `POST /api/eval/actors` — permitted **only** when `app.eval.enabled=true` (`EVAL_ENABLED=true`). Never wildcarded to `/api/eval/**`.
- Internal async dispatch rule: `.dispatcherTypeMatchers(DispatcherType.ASYNC).permitAll()` allows Servlet async completion dispatches after the initial `REQUEST` dispatch for `GET /api/orders/{id}/track` has already passed authentication and ownership authorization. External `REQUEST` dispatches remain strictly protected.
- Role-based route rules:
  - `POST /api/orders` → `CUSTOMER`
  - `GET /api/orders/*/track` → `CUSTOMER` (owning) or `ADMIN`
  - `POST /api/support/ask` → `CUSTOMER` (own/latest order) or `ADMIN` (explicit `orderId` required)
  - `POST /api/orders/*/status` → `RESTAURANT` (owning) or `RIDER` (assigned)
  - `POST /api/orders/*/dispatch` → `RESTAURANT` (owning) or `ADMIN`
  - `POST /api/orders/*/cancel` → `CUSTOMER` (own `PLACED`), `RESTAURANT` (own unassigned `PLACED`/`ACCEPTED`/`READY`), or `ADMIN` (non-`DELIVERED`); `RIDER` forbidden (`403`)
  - `POST /api/riders/*/location`, `GET /api/riders/*/offers`, `POST /api/riders/*/offers/*/accept`, `POST /api/riders/*/offers/*/reject` → `RIDER` (own ID only)
  - `GET /api/restaurants` → `CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN` (safe summary fields only)
  - `PUT /api/restaurants/*/location` → `RESTAURANT` (own ID only)
  - All other routes → `authenticated()`

## Core Workflows

### 1. Payment Webhook Verification & Acceptance (M6)

```mermaid
sequenceDiagram
    participant P as Payment Provider
    participant C as PaymentWebhookController
    participant V as SignatureVerifier
    participant S as PaymentWebhookServiceImpl
    participant DB as PostgreSQL
    participant E as TrackingEventListener (AFTER_COMMIT)

    P->>C: POST /api/payments/webhook (raw byte[], X-Signature)
    C->>V: verify(rawBody, X-Signature)
    Note over V: Fail closed if secret blank<br/>Check t within ±tolerance<br/>HMAC-SHA256(secret, "<t>.<rawBody>")<br/>MessageDigest.isEqual
    V-->>C: Valid (or 401)
    C->>S: processWebhook(rawBody)
    S->>DB: Insert payment_webhook_events (UNIQUE event_id)
    S->>DB: SELECT order FOR UPDATE
    S->>S: Compare amount (BigDecimal.compareTo)
    S->>DB: Set payment_status=PAID, status=ACCEPTED, mark PROCESSED
    S->>E: Publish OrderStatusChangedEvent (inside tx)
    DB-->>E: Delivered strictly AFTER_COMMIT to SSE hub
```

- Unsupported signed event types are persisted as `IGNORED`.
- Sequential and concurrent duplicates are serialized by the `UNIQUE (event_id)` constraint and `SELECT ... FOR UPDATE`, returning HTTP `200` without re-processing.
- `OrderServiceImpl` enforces the same payment-first rule: a restaurant cannot transition an unpaid `PLACED` order to `ACCEPTED`.
- Late `payment.succeeded` webhooks arriving after an order is `CANCELLED` are recorded as `IGNORED` under `SELECT ... FOR UPDATE` and never reopen or accept the order.

### 2. Rider Location Tracking (M3)

- `POST /api/riders/{id}/location` validates `ROLE_RIDER` + UUID match and performs two Redis writes via `StringRedisTemplate`:
  - `GEOADD tomato:riders:locations <lng> <lat> <riderId>` (no TTL)
  - `SET tomato:riders:last-seen:<riderId> <epochMs> EX 60` (`ONLINE_TTL = 60s`)
- After both Redis writes succeed, `RiderLocationUpdatedEvent` is published in-process.
- `getRiderLocation(UUID)` and `countNearbyOnlineRiders(...)` are **strictly read-only** (never mutate/prune Redis and never return expired coordinates).
- `findNearbyOnlineRiders(...)` (used by dispatch) lazily prunes expired GEO members during `GEOSEARCH`.

### 3. Automatic Rider Dispatch & Concurrency Protection (M4)

```mermaid
flowchart LR
    REST["RESTAURANT<br/>POST /api/orders/{id}/status<br/>(READY)"] -->|Commits READY| PG[("PostgreSQL<br/>orders, rider_offers,<br/>rider_dispatch_profiles")]
    REST -->|After commit| MQ["RabbitMQ<br/>tomato.dispatch.exchange<br/>→ order-ready.queue"]
    MQ --> CONSUMER["OrderDispatchEventListener<br/>DispatchServiceImpl"]
    CONSUMER -->|GEOSEARCH + TTL check| REDIS[("Redis GEO<br/>tomato:riders:locations")]
    CONSUMER -->|Lock order + create PENDING offer<br/>30s expiry| PG
    SWEEP["OfferExpiryScheduler<br/>(every 5s)"] -->|Expire & re-publish| MQ
```

- **No in-memory dispatch locks**: all concurrency invariants are enforced in PostgreSQL.
- **Pessimistic locking (`SELECT ... FOR UPDATE`)**: `findByIdForUpdate` serializes concurrent offer creations and accepts on `orders` and `rider_offers`.
- **Partial unique indexes**:
  - `uk_rider_offers_one_pending_per_order` (`WHERE status = 'PENDING'`) prevents duplicate active offers on RabbitMQ redelivery.
  - `uk_rider_offers_one_accepted_per_order` (`WHERE status = 'ACCEPTED'`) prevents double assignment.
  - `uk_rider_offers_order_rider` (`UNIQUE (order_id, rider_id)`) prevents re-offering to the same rider.
- **Atomic capacity reservation**: conditional `UPDATE rider_dispatch_profiles SET active_order_count = active_order_count + 1 WHERE rider_id = :riderId AND active_order_count < max_capacity`, backed by a DB `CHECK` constraint.
- **Optimistic locking**: `@Version` on `orders` and `rider_offers`.
- **Capacity release & automatic redispatch**:
  - Transitioning an assigned order to `DELIVERED` atomically decrements `active_order_count`.
  - Cancelling an assigned order (`POST /api/orders/{id}/cancel`) atomically decrements `active_order_count` once and publishes `RiderCapacityReleasedEvent`.
  - `CapacityReleaseRedispatchListener` (`@TransactionalEventListener(AFTER_COMMIT)`) triggers bounded redispatch (`batch-size: 20`, cooldown `0`) on `OrderStatusChangedEvent(DELIVERED)` and `RiderCapacityReleasedEvent` (never on `OrderStatusChangedEvent(CANCELLED)` itself, avoiding duplicate triggers).
  - `UnassignedOrderRedispatchScheduler` periodically sweeps bounded batches of unassigned `READY` orders with no active `PENDING` offer (default `15s` interval, batch `50`, per-order in-memory cooldown `15s`).
  - Both paths delegate to `DispatchServiceImpl.processOrderReady()` as the single assignment authority.
- **After-commit hook**: accepting an offer publishes `OrderRiderAssignedEvent` (delivered to SSE only after commit).
- **Order cancellation lock ordering**: `OrderServiceImpl.cancelOrder` locks `PENDING` `rider_offers` (`ORDER BY o.id ASC`, `PESSIMISTIC_WRITE`) before locking `orders` (`findByIdForUpdate`), matching `DispatchServiceImpl.acceptOffer` to stay deadlock-free.
  - Role rules: `CUSTOMER` (own `PLACED`), `RESTAURANT` (own unassigned `PLACED`/`ACCEPTED`/`READY`), `ADMIN` (non-`DELIVERED`), `RIDER` (`403`).
  - Repeat cancels are idempotent (`alreadyCancelled = true`, no duplicate events or capacity decrements).
  - `PAID` orders move to `REFUND_PENDING` (`refundRequired = true`); no automatic refund provider call is made.
  - Live authenticated verification via `backend/test-order-cancellation.ps1` confirmed HTTP `200` (`CANCELLED`) on the first call, HTTP `200` (`alreadyCancelled: true`) on the repeat call, and unchanged unrelated orders, total offers, and rider capacity in PostgreSQL.
- Dispatch queries batch Redis last-seen lookups (`multiGet`), candidate `rider_dispatch_profiles` (`findAllById`), and unexpired pending offer counts (`countPendingOffersByRiderIds` with `GROUP BY rider_id`), scanning up to `DISPATCH_MAX_CANDIDATES` (default `100`).
- Poison messages route to `tomato.dispatch.order-ready.dlq` via `tomato.dispatch.dlx` after bounded retries (`max-attempts: 3`, `default-requeue-rejected: false`, `concurrency: 1`).

### 4. Live Order Tracking (SSE) & ETA (M5)

- **Events**: `snapshot`, `order-status`, `rider-assigned`, `rider-location`, `rider-offline`.
- **In-process event flow**:
  - `OrderStatusChangedEvent` and `OrderRiderAssignedEvent` are handled via `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` (no fallback execution).
  - `RiderLocationUpdatedEvent` is handled via `@EventListener` (published only after Redis writes succeed).
  - Listener exceptions are isolated and logged so tracking failures never roll back order, payment, dispatch, or location API calls.
- **`OrderTrackingHub`**:
  - Manages `SseEmitter` subscriptions indexed by `orderId` and `riderId` in process memory.
  - Thread-safe registration/unregistration inside `ConcurrentHashMap.compute(...)` prevents subscribe/unsubscribe races and cleans up unused rider index entries.
  - Ignores out-of-order GPS events with older timestamps.
  - Sends periodic heartbeats (`TRACKING_HEARTBEAT_INTERVAL_MS`, default `15s`) and cleans up emitters on completion, timeout, and IO errors.
  - Closes streams after terminal statuses (`DELIVERED`, `CANCELLED`).
- **`TrackingMaintenanceScheduler`**:
  - Checks active tracked riders every `TRACKING_OFFLINE_CHECK_INTERVAL_MS` (default `10s`) using `getRiderLocation()`.
  - Emits a single `rider-offline` event only on an online → offline transition (duplicate suppression).
- **`EtaCalculator`**:
  - Uses Haversine distance × `road-factor` (`1.3`) at `average-speed-kmh` (`25.0`), with `pickup-buffer-minutes` (`2`) and `arrival-threshold-km` (`0.1`).
  - Phases: `PREPARING`, `AWAITING_RIDER`, `TO_PICKUP`, `TO_DESTINATION`, `RIDER_OFFLINE`, `COMPLETED`, `CANCELLED`.
  - Returns `null` when coordinates are unavailable or the rider is offline — never fabricates ETAs.
- **No long-lived DB transaction**: `OrderTrackingController` loads the initial snapshot before opening the `SseEmitter` stream.

### 5. Hybrid AI Customer Support (M7)

```mermaid
flowchart LR
    REQ["POST /api/support/ask<br/>CUSTOMER / ADMIN"] --> SVC["SupportServiceImpl<br/>(no outer @Transactional)"]
    SVC --> AUTH["Resolve orderId &<br/>enforce ownership / ADMIN"]
    AUTH --> TOOLS["SupportToolServiceImpl<br/>(read-only tools)"]
    TOOLS --> CLS["DelayReasonClassifier<br/>(deterministic priority)"]
    CLS --> GEN{"SUPPORT_AI_ENABLED=true<br/>& config present?"}
    GEN -->|No| DET["DeterministicSupportAnswerGenerator<br/>(always available)"]
    GEN -->|Yes| LLM["ExternalLlmSupportAnswerGenerator<br/>(RestClient, sanitized facts)"]
    LLM -->|Timeout / 429 / 5xx /<br/>invalid output| DET
```

- **Read-only diagnostic tools**: `get_order_tracking_snapshot`, `get_order_payment_status`, `get_order_dispatch_attempts`, `check_nearby_online_riders` (strictly non-mutating).
- **Privacy & safety**: authorization executes **before** any diagnostic repository or Redis query. Only sanitized non-PII diagnostics and the customer question are sent to the LLM; no database access, JWTs, or secrets are ever exposed.
- **Fallback guarantee**: any provider error, timeout, malformed JSON, blank output, or oversized response seamlessly falls back to `DeterministicSupportAnswerGenerator`.

### 6. Conditional Evaluator Hook (M8)

- Registered **only** when `app.eval.enabled=true` (`EVAL_ENABLED=true`).
- Reuses `PasswordService` (BCrypt), `JwtService`, `RiderLocationService`, and `RestaurantLocationService` inside a `@Transactional` boundary.
- Registers each rider ID in `seededRedisRiderIds` **before** calling `riderLocationService.updateLocation(...)`, so even a partial failure between `GEOADD` and `SET` triggers best-effort Redis cleanup without masking the original exception.

## Key Design Decisions & Trade-Offs

| Decision | Benefit | Trade-Off / Limitation |
| --- | --- | --- |
| Modular monolith | Simple local dev, single transactional boundary, low operational overhead | Requires discipline to preserve module boundaries |
| SSE over WebSockets | Unidirectional server → client updates over standard HTTP; fits `fetch()` + Bearer JWT cleanly | No client-to-server streaming on the same socket |
| In-process `OrderTrackingHub` | Zero extra broker infrastructure for a single-instance deployment | Not horizontally scalable without Redis Pub/Sub or similar fan-out |
| In-memory redispatch cooldown (`ConcurrentHashMap`) | Prevents rapid retry loops with zero schema changes | Resets on restart and is per-JVM (DB locks/uniqueness still prevent duplicates) |
| Redis GEO + 60s last-seen key (no DB GPS history) | Low latency and zero write amplification on PostgreSQL | `tomato:riders:locations` has no TTL and relies on lazy pruning during dispatch searches |
| PostgreSQL row locks & partial unique indexes | Correctness across restarts and multiple dispatch consumers | Slight lock contention per order (acceptable for order-level granularity) |
| Payment-first state machine + raw-body HMAC | Prevents unpaid order acceptance, tampering, and replay attacks | Requires accurate server clock sync within `±PAYMENT_WEBHOOK_TOLERANCE_SECONDS` |
| Hybrid AI support (deterministic default) | Works reliably with zero external API keys, cost, or latency risk | Less conversational phrasing when `SUPPORT_AI_ENABLED=false` |
| `fetch()` + `ReadableStream` for SSE | Sends `Authorization: Bearer <token>` header; avoids JWTs in URLs/logs | Slightly more client parsing logic than native `EventSource` |

## Known Limitations

- Single-instance in-memory SSE event hub (`OrderTrackingHub` — no multi-instance fan-out).
- In-memory redispatch cooldown map (`lastRedispatchAttemptByOrder` in `DispatchServiceImpl`) resets on restart and is not shared across instances.
- No automated refund provider integration (`PAID → REFUND_PENDING` tracks refund liability only).
- No automated admin seeding or admin order-status override endpoint (`POST /api/orders/{id}/status`).
- No `GET /api/orders` list endpoint and no Cancel Order button in the frontend UI yet.
- Local `docker-compose.yml` Redis runs without `--requirepass`; `REDIS_PASSWORD` must stay empty locally.
- External LLM live provider integration has not been verified (`SUPPORT_AI_ENABLED=false` by default; mocked HTTP tests only).
- No Testcontainers configured in `backend/pom.xml`, and no `Dockerfile` / CI workflow yet.
