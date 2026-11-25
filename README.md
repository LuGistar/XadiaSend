# XadiaSend

Statistiksystem für einen privaten Minecraft-Server: Eine **rein clientseitige** Fabric-Mod liest die
Statistiken des lokalen Spielers (wie das Statistikmenü, nur unsichtbar) und überträgt sie an ein
FastAPI-Backend mit PostgreSQL. Eine Website liest die Daten über eine öffentliche REST-API.

* Keine Änderungen am Minecraft-Server, Spieler ohne Mod spielen normal weiter.
* Erfasst wird nur auf einem konfigurierten Server; jeder Client sendet nur seine eigenen Daten.
* Historische Vanilla-Statistiken (Spielzeit, abgebaute Blöcke, Mob-Kills, Player Kills, Tode) werden übernommen.
* Absolute Werte, idempotente Übertragungen, Schutz vor veralteten Snapshots, Offline-Warteschlange.

| Komponente | Technik |
|---|---|
| Mod | Minecraft 26.3, Fabric Loader 0.20.1, Fabric API 0.167.0+26.3, Loom 1.19.4, Java 25, Gradle 9.8.2 |
| Backend | Python 3.13, FastAPI 0.165, SQLAlchemy 2.1, Pydantic 2.14, Alembic 1.20, psycopg 3.3, Uvicorn 0.54 |
| Betrieb | Docker Compose (PostgreSQL 17), optional externer Traefik, GitHub Actions |

## Inhalt

* [Mod-README](mod/README.md) – Bauen, Installieren, Konfigurieren der Fabric-Mod
* [Backend-README](backend/README.md) – Deployment, Umgebungsvariablen, Token-CLI, Entwicklung
* [Architektur](docs/architecture.md) – Aufbau, Datenfluss, Architekturentscheidungen
* [API](docs/api.md) – alle Endpunkte mit Beispielen (Swagger: `/docs`)
* [Installation](docs/installation.md) – Deployment, Tokens, Mod, Tests, manuelle Testliste
* [Einschränkungen](docs/limitations.md) – was exakt, geschätzt oder nur teilweise erfasst wird

## Projektstruktur

```text
XadiaSend/
├── mod/                       Fabric-Mod (Gradle)
│   ├── src/main/              Minecraft-unabhängiger Kern (Config, Queue, HTTP, Sessions, Logik)
│   ├── src/client/            Minecraft-Anbindung (Entrypoint, Tracker, Mixins)
│   ├── src/test/              JUnit-Tests des Kerns
│   └── src/gametest/          Echter Client-Integrationstest (nicht in der JAR)
├── backend/                   FastAPI-Backend
│   ├── app/{api,models,schemas,services}
│   ├── migrations/            Alembic
│   ├── scripts/tokens.py      Token-CLI
│   └── tests/                 Pytest (PostgreSQL)
├── docs/
├── .github/workflows/         CI: mod.yml, backend.yml
├── docker-compose.yml         db + migrate + backend
├── docker-compose.traefik.yml optionales Traefik-Override
└── .env.example
```

## Schnellstart

### Backend deployen

```bash
cp .env.example .env              # POSTGRES_PASSWORD setzen!
docker compose up -d --build
curl http://127.0.0.1:8000/health # {"status":"ok","database":"ok"}
```

Swagger-UI: `http://127.0.0.1:8000/docs`. Für Traefik siehe [Installation](docs/installation.md#externer-traefik).

### Token erzeugen

Entweder ein gemeinsamer Token für den Freundeskreis (`SHARED_API_TOKEN` in `.env`, beim Mod-Build als
`XADIASEND_DEFAULT_TOKEN` eingebaut, siehe [Installation](docs/installation.md#gemeinsamer-token-freundeskreis))
oder persönliche Tokens:

```bash
docker compose exec backend python -m scripts.tokens create --uuid <Minecraft-UUID> --name <Spielername>
```

### Mod bauen

```bash
cd mod
XADIASEND_DEFAULT_TOKEN=<SHARED_API_TOKEN> ./gradlew build   # → mod/build/libs/xadiasend-1.0.0.jar
```

### Mod installieren und konfigurieren

JAR und Fabric API nach `.minecraft/mods/` – mit eingebautem Token ist das alles. Optional lassen sich Werte in
`config/xadiasend.json` überschreiben (leer = Standard; die Serveradresse kommt sonst vom Backend):

```json
{
  "enabled": true,
  "backendUrl": "https://stats.example.com",
  "apiToken": "xs_…",
  "serverAddress": "play.example.com",
  "syncIntervalSeconds": 60,
  "heartbeatIntervalSeconds": 15,
  "requestTimeoutSeconds": 5,
  "trackPlayerKills": true,
  "debugLogging": false
}
```

## API-Verwendung (Website)

```bash
curl https://stats.example.com/api/v1/players
curl https://stats.example.com/api/v1/players/<uuid>            # Profil mit Top-3-Listen
curl https://stats.example.com/api/v1/players/<uuid>?top=10
curl https://stats.example.com/api/v1/players/<uuid>/statistics
curl https://stats.example.com/api/v1/players/<uuid>/kills?page=1&page_size=25
curl https://stats.example.com/api/v1/players/<uuid>/sessions
curl https://stats.example.com/api/v1/leaderboards?metric=playtime&limit=10
curl https://stats.example.com/api/v1/status                    # wer ist gerade online (mit Mod)
```

Browser-Zugriff von einer anderen Domain erfordert `CORS_ORIGINS` in `.env`.

## Was wird wie genau erfasst?

| Daten | Genauigkeit |
|---|---|
| Spielzeit, abgebaute Blöcke, getötete Mobs, Player Kills (Summe), Tode | exakt, inkl. Historie (native Statistik) |
| Platzierte Blöcke `top_blocks_placed` | **geschätzt** aus `minecraft:used` der Block-Items, inkl. Historie |
| Platzierte Blöcke `top_blocks_placed_confirmed` | exakt vom Server bestätigt, nur seit Installation |
| Namen getöteter Spieler | aus Todesnachrichten, nur seit Installation; `untracked_player_kill_count` zeigt die Lücke |
| Online-Status, Sessions | nur Spieler mit Mod |

Details: [docs/limitations.md](docs/limitations.md).

## Fehlerbehebung

| Symptom | Ursache / Lösung |
|---|---|
| Log: `Tracking is DISABLED` | `config/xadiasend.json` unvollständig/ungültig – Gründe stehen direkt darüber im Log |
| Log: `Not tracking this connection` | `serverAddress` passt nicht zur Adresse in der Serverliste (Groß/Klein und Port 25565 sind egal) |
| Log: `Backend refused the API token` | Token falsch, deaktiviert oder für eine andere UUID registriert (Offline-Mode-UUID beachten) |
| Log: `Could not send … retrying` | Backend nicht erreichbar; Daten bleiben in `.minecraft/xadiasend/pending-queue.json` |
| Spieler nie online | Heartbeats kommen nicht an (Firewall/URL); `GET /api/v1/status` prüfen |
| `docker compose up` bricht mit `Set POSTGRES_PASSWORD` ab | `.env` fehlt oder Passwort leer |
| Website erhält CORS-Fehler | Origin in `CORS_ORIGINS` eintragen, `docker compose up -d` |
| `409 stale_snapshot` im Backend-Log | normal nach Uhrzeitsprüngen oder verspäteten Übertragungen; neuerer Stand ist bereits gespeichert |

Mit `"debugLogging": true` protokolliert die Mod jede Übertragung und jede erkannte Platzierung/Todesnachricht.
Tokens erscheinen nie vollständig im Log.

## Entwicklung

Siehe [docs/installation.md](docs/installation.md#4-lokale-entwicklung) und [CLAUDE.md](CLAUDE.md).

## Lizenz

CC0-1.0 (vom Fabric-Template übernommen, siehe `mod/LICENSE`).
