# Architecture — Tomato Live

## Overview

Tomato Live is designed as a **modular monolith** rather than separate microservices. A single deployable Spring Boot backend keeps local development, testing, refactoring, and transactions simple while organizing future domains into isolated modules under `com.tomatolive.modules.*`.

## High-Level Diagram

```mermaid
flowchart LR
    UI["React + Vite Frontend<br/>(Port 5173)"] -->|Axios HTTP| API["Spring Boot Backend<br/>Modular Monolith (Port 8080)"]

    subgraph Backend["backend/ (com.tomatolive)"]
        CFG["config/<br/>Security, CORS, OpenAPI,<br/>Redis, RabbitMQ"]
        COMMON["common/<br/>HealthController & DTOs"]
        MOD["modules/<br/>(Phase 2+ domain modules)"]
    end

    API --> PG[("PostgreSQL 16 + PostGIS<br/>(Port 5432)")]
    API --> REDIS[("Redis 7<br/>(Port 6379)")]
    API --> MQ[("RabbitMQ 3.13<br/>AMQP 5672 / UI 15672")]
```

## Component Responsibilities (Phase 1)

| Component | Technology | Responsibility in Phase 1 |
| --- | --- | --- |
| `frontend/` | React 19, Vite 6, Tailwind CSS 4, React Router 7, Axios | App shell, routing, environment-based API client, honest live connectivity check to `/api/health`. |
| `backend/` | Java 17, Spring Boot 3.4, Maven | Modular monolith entrypoint, security baseline, CORS, OpenAPI/Swagger UI (`/docs`), infrastructure wiring, `/api/health` and `/actuator/health`. |
| PostgreSQL + PostGIS | `postgis/postgis:16-3.4` | Primary relational database with geospatial extension ready for future location queries (`hibernate-spatial` included). |
| Redis | `redis:7-alpine` | In-memory store configured via `RedisTemplate<String, Object>` (JSON serialization) for future caching and live state. |
| RabbitMQ | `rabbitmq:3.13-management-alpine` | Message broker configured with `Jackson2JsonMessageConverter` and management UI for future async event workflows. |

## Backend Package Structure

```text
backend/src/main/java/com/tomatolive/
├── TomatoLiveApplication.java
├── config/
│   ├── CorsConfig.java        # Origins loaded from CORS_ALLOWED_ORIGINS
│   ├── OpenApiConfig.java     # OpenAPI metadata; Swagger UI served at /docs
│   ├── RabbitMqConfig.java    # JSON message converter & RabbitTemplate
│   ├── RedisConfig.java       # RedisTemplate with String keys & JSON values
│   └── SecurityConfig.java    # Stateless security; permits health & docs only
├── common/
│   ├── controller/
│   │   └── HealthController.java  # GET /api/health
│   └── dto/
│       └── HealthResponse.java
└── modules/                   # Reserved for Phase 2+ domain modules
```

## Security Baseline (Phase 1)

- Sessions are **stateless** (`SessionCreationPolicy.STATELESS`).
- CSRF, HTTP Basic, and form login are disabled in preparation for API authentication.
- Public routes in Phase 1:
  - `/api/health`
  - `/actuator/health` and `/actuator/health/**`
  - `/docs`, `/docs/**`, `/swagger-ui.html`, `/swagger-ui/**`, `/v3/api-docs/**`
- All other routes require authentication by default (returning `403` until authentication is implemented).
- Credentials are never hardcoded; `.env` is gitignored and loaded via `spring.config.import` (backend) and Docker Compose variable substitution.

## Scope Boundary

### Included in Phase 1
- Project folder structure and documentation
- Docker Compose infrastructure (PostgreSQL/PostGIS, Redis, RabbitMQ)
- Spring Boot Maven backend with infrastructure configuration, Swagger UI at `/docs`, and health check
- React + Vite frontend with Tailwind CSS, React Router, Axios, and env-based backend URL

### Intentionally Deferred to Later Phases
- User authentication and JWT
- Orders and menu management
- Payments
- Rider dispatch and geospatial matching
- Live rider tracking / WebSockets
- AI features
- Database migrations (Flyway/Liquibase) and domain entities
- Domain RabbitMQ exchanges, queues, and consumers
