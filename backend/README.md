# XadiaSend – Backend

FastAPI-Backend mit PostgreSQL. Es nimmt die Daten der XadiaSend-Mod entgegen (Bearer-Token pro Spieler) und
stellt sie über eine öffentliche REST-API für eine Website bereit.

| | Version |
|---|---|
| Python | 3.13 |
| FastAPI / Starlette | 0.165.0 / 1.10.0 |
| SQLAlchemy / psycopg | 2.1.9 / 3.3.9 |
| Pydantic / pydantic-settings | 2.14.4 / 2.16.3 |
| Alembic | 1.20.1 |
| Uvicorn | 0.54.0 |
| PostgreSQL | 17 |

## Deployment

Empfohlen über Docker Compose im Repository-Root (siehe [../README.md](../README.md)):

```bash
cp .env.example .env     # POSTGRES_PASSWORD setzen
docker compose up -d --build
```

Der Service `migrate` führt `alembic upgrade head` einmalig aus, danach startet `backend`.
Die Anwendung selbst ändert das Datenbankschema nie.

## Konfiguration (Umgebungsvariablen)

| Variable | Bedeutung | Standard |
|---|---|---|
| `DATABASE_URL` | `postgresql+psycopg://user:pass@host:5432/db` | – (Pflicht) |
| `CORS_ORIGINS` | kommagetrennte Website-Origins für Browserzugriffe | leer (CORS aus) |
| `OFFLINE_AFTER_SECONDS` | Sekunden ohne Heartbeat bis „offline“ | 45 |
| `LOG_LEVEL` | Log-Level | INFO |

## Token-CLI

```bash
python -m scripts.tokens create --uuid <Minecraft-UUID> --name <Spielername> [--label "PC"]
python -m scripts.tokens list [--uuid <UUID>]
python -m scripts.tokens disable --id <ID>
python -m scripts.tokens enable --id <ID>
```

Im Container: `docker compose exec backend python -m scripts.tokens …`. Der Token wird nur einmal angezeigt;
gespeichert wird ausschließlich sein SHA-256-Hash.

## API

* Schreibend (Token): `POST /api/v1/session/{start,heartbeat,end}`, `/api/v1/statistics/sync`,
  `/api/v1/events/kills`, `/api/v1/events/placements`
* Lesend (öffentlich): `GET /api/v1/players`, `/players/{uuid}`, `/players/{uuid}/statistics`,
  `/players/{uuid}/kills`, `/players/{uuid}/sessions`, `/leaderboards`, `/status`, `/health`

Swagger-UI unter `/docs`, Vertrag und Semantik in [../docs/api.md](../docs/api.md).

## Aufbau

```text
app/api/        Router (write.py für die Mod, read.py für die Website), Abhängigkeiten, Fehlerformat
app/services/   Geschäftslogik (Sessions, Statistiken, Kills, Abfragen, Tokens)
app/models/     SQLAlchemy-Modelle
app/schemas/    Pydantic-Modelle für Requests und Responses
migrations/     Alembic-Migrationen
scripts/        Token-CLI
tests/          Pytest-Integrationstests gegen PostgreSQL
```

## Lokale Entwicklung und Tests

```bash
python -m venv .venv
.venv/bin/pip install -r requirements-dev.txt          # Windows: .venv\Scripts\pip ...
docker run -d --name xadiasend-dev-pg -e POSTGRES_USER=xadia -e POSTGRES_PASSWORD=xadia_test \
  -e POSTGRES_DB=xadiasend_test -p 127.0.0.1:55432:5432 postgres:17-alpine

export DATABASE_URL=postgresql+psycopg://xadia:xadia_test@127.0.0.1:55432/xadiasend_test
alembic upgrade head
uvicorn app.main:app --reload

export TEST_DATABASE_URL=$DATABASE_URL     # Tabellen werden geleert – nie gegen echte Daten!
pytest -v
ruff check . && ruff format --check .
alembic check                               # Modelle und Migrationen stimmen überein
```
