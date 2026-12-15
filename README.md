# Payments Ledger

A learning project for a double-entry payments ledger. It is not production-ready, does not authenticate users, and must not handle real money.

## Primitives

- Java 25
- Spring Boot 4.2.0
- Maven 3.9.12
- PostgreSQL 18.1
- Flyway
- Testcontainers
- Docker Compose

## Setup

1. Install Docker Desktop with Docker Compose, or install the Docker CLI and Colima.
2. Install Java 25. The Makefile selects it automatically on macOS.
3. If using Colima, run `colima start --vm-type=vz --vz-rosetta`.
4. Run `make up`.
5. Run `make run`.
6. Open `http://localhost:8080/actuator/health`.

## Commands

```bash
make up
make run
make test
make down
```
