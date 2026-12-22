# Tomato Live

Order Dispatch and Live Tracking Backend built as a **modular monolith** with Java 17, Spring Boot 3.x, React + Vite, PostgreSQL/PostGIS, Redis, and RabbitMQ.

> **Current status: Phase 1 (Foundation)**
> No business logic (authentication/JWT, orders, payments, dispatch, rider tracking, or AI) is implemented yet.

## Project Structure

```text
Tomato-Live/
├── backend/                  # Spring Boot 3.x (Java 17, Maven) modular monolith
├── frontend/                 # React + Vite + Tailwind CSS + Axios + React Router
├── docker-compose.yml        # PostgreSQL (PostGIS), Redis, RabbitMQ
├── .env.example              # Root environment variable template
├── .gitignore
├── README.md
└── ARCHITECTURE.md
```

## Prerequisites

- **Java 17** (JDK 17)
- **Apache Maven** 3.9+
- **Node.js** 18+ and **npm**
- **Docker Desktop** with Docker Compose

## Quick Start (PowerShell)

Run all commands from the `Tomato-Live` root folder unless noted otherwise.

### 1. Create environment files

```powershell
Copy-Item .env.example .env
Copy-Item frontend\.env.example frontend\.env
```

Edit `.env` and replace the placeholder values (`change_me_*`) with your own local credentials. Never commit `.env` files.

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

The backend automatically loads `../.env` (and `backend/.env` if present) through `spring.config.import`.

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
| Actuator Health Check (includes DB/Redis/RabbitMQ when running) | http://localhost:8080/actuator/health |
| Swagger UI (OpenAPI docs) | http://localhost:8080/docs |
| OpenAPI JSON spec | http://localhost:8080/v3/api-docs |
| RabbitMQ Management Dashboard | http://localhost:15672 |

## Build & Test Commands (PowerShell)

### Backend

```powershell
Set-Location backend
mvn test
mvn clean package
```

### Frontend

```powershell
Set-Location frontend
npm run build
```

## Next Steps

Phase 2 will begin after Phase 1 review and approval.
