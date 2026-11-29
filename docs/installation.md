# Installation, Betrieb und Tests

## 1. Backend mit Docker Compose

Voraussetzungen: Docker Engine mit Compose v2.24+ (für `!reset` im Traefik-Override).

```bash
cp .env.example .env
# POSTGRES_PASSWORD setzen (z. B. openssl rand -hex 32), CORS_ORIGINS auf die Website anpassen
# Hinweis: Das Passwort steht unkodiert in DATABASE_URL – keine Zeichen wie @ : / # % ? verwenden.
docker compose up -d --build
docker compose ps            # db: healthy, migrate: exited (0), backend: healthy
curl http://127.0.0.1:8000/health
```

Ablauf beim Start: `db` wird gesund → `migrate` führt `alembic upgrade head` aus und beendet sich →
`backend` startet. Die Datenbank hat keinen veröffentlichten Port. Das Backend lauscht standardmäßig nur auf
`127.0.0.1:${BACKEND_PORT}`; mit `BACKEND_BIND_ADDRESS=0.0.0.0` wird es extern erreichbar.

Updates: `git pull && docker compose up -d --build` (Migrationen laufen automatisch über `migrate`).

### Externer Traefik

1. In `.env` setzen:
   ```env
   COMPOSE_FILE=docker-compose.yml:docker-compose.traefik.yml   # Windows: ; statt :
   TRAEFIK_NETWORK=traefik          # vorhandenes externes Docker-Netzwerk von Traefik
   TRAEFIK_HOST=stats.example.com
   TRAEFIK_ENTRYPOINT=websecure
   ```
2. `docker compose up -d --build`. Der Backend-Container hängt dann zusätzlich im Traefik-Netzwerk, ohne
   Host-Port. Ein Zertifikats-Resolver kann bei Bedarf in `docker-compose.traefik.yml` ergänzt werden.

## 2. Tokens verwalten

Jeder Spieler braucht einen eigenen Token, gebunden an seine **Minecraft-UUID auf dem Server**
(Online-Mode: Account-UUID, z. B. über https://mcuuid.net oder `/data get entity <Name> UUID` ermittelbar;
Offline-Mode: Offline-UUID).

```bash
docker compose exec backend python -m scripts.tokens create --uuid <UUID> --name <Spielername> --label "PC"
docker compose exec backend python -m scripts.tokens list
docker compose exec backend python -m scripts.tokens disable --id <ID>
docker compose exec backend python -m scripts.tokens enable --id <ID>
```

`create` zeigt den Token genau einmal an; gespeichert wird nur der SHA-256-Hash.

### Gemeinsamer Token (Freundeskreis)

Statt persönlicher Tokens kann das Backend einen gemeinsamen Token für **alle** Spieler akzeptieren. Er wird
beim Bauen in die Mod-JAR eingebaut, die Spieler müssen nichts konfigurieren. Jeder, der die JAR hat, kann
damit Daten für beliebige Spieler-UUIDs schreiben – die JAR also nur bewusst weitergeben. Persönliche Tokens
funktionieren weiterhin parallel.

In `.env`:

```env
SHARED_API_TOKEN=<openssl rand -hex 32>          # mindestens 24 Zeichen
MINECRAFT_SERVER_ADDRESS=play.example.com        # wählt den Statistikbestand und wird der Mod beim Start mitgeteilt
```

Optional zeigt der Mod im Pause-Menü (Esc) ganz unten einen Link an, der beim Anklicken den Browser öffnet.
URL und Beschriftung kommen ebenfalls aus der `.env` des Backends:

```env
PAUSE_MENU_LINK_URL=https://stats.example.com/   # nur http(s); leer = kein Link
PAUSE_MENU_LINK_LABEL=Statistiken ansehen         # leer = die URL wird angezeigt
```

Danach `docker compose up -d`. Token wechseln: neuen Wert setzen, Backend neu starten, Mod neu bauen und
verteilen.

### Minecraft-Server wechseln

Setze `MINECRAFT_SERVER_ADDRESS` in der `.env` des Backends, das die Website verwendet,
und starte `docker compose up -d --build`. Die API zeigt Spieler, Online-Status und Ranglisten
für diese Adresse. Beim ersten Wechsel ist der Bestand leer, bis die Spieler mit der
aktuellen Mod auf dem eingestellten Minecraft-Server spielen. Bisherige Daten ohne
Serverzuordnung bleiben in der Datenbank erhalten. Persönliche Tokens und der gemeinsame Token
gelten weiterhin. Starte Minecraft mit der aktualisierten Mod neu und leere gegebenenfalls
`serverAddress` in `config/xadiasend.json`, damit die Mod die Adresse vom Backend übernimmt.

## 3. Mod bauen und installieren

Voraussetzungen: JDK 25.

```bash
cd mod
XADIASEND_DEFAULT_TOKEN=<SHARED_API_TOKEN> ./gradlew build
# Windows PowerShell: $env:XADIASEND_DEFAULT_TOKEN="<SHARED_API_TOKEN>"; .\gradlew.bat build
```

Ohne `XADIASEND_DEFAULT_TOKEN` enthält die JAR keinen Token (Gradle warnt), dann muss jeder Spieler
`apiToken` selbst eintragen. Der Token landet nur in der Mod-JAR, nicht im Repository und nicht in der
`-sources.jar`.

Ergebnis: `mod/build/libs/xadiasend-1.0.0.jar` (die `-sources.jar` wird nicht benötigt).

Installation beim Spieler:

1. Fabric Loader ≥ 0.20.1 für Minecraft 26.3 installieren.
2. Fabric API `0.167.0+26.3` (oder neuer für 26.3) und `xadiasend-1.0.0.jar` nach `.minecraft/mods/` kopieren.
3. Mit eingebautem Token ist nichts weiter zu tun: Backend-URL (`https://backend.xadia.luluksa.de`) und Token
   sind Standardwerte, die Serveradresse kommt vom Backend.
4. Optional (oder ohne eingebauten Token): `config/xadiasend.json` (beim ersten Start erzeugt) anpassen und
   Minecraft neu starten. Leere Werte bedeuten „Standard“:

```json
{
  "enabled": true,
  "backendUrl": "https://stats.example.com",
  "apiToken": "xs_…persönlicher Token…",
  "serverAddress": "play.example.com",
  "syncIntervalSeconds": 60,
  "heartbeatIntervalSeconds": 15,
  "requestTimeoutSeconds": 5,
  "trackPlayerKills": true,
  "debugLogging": false
}
```

Gültige Bereiche: `syncIntervalSeconds` 10–3600, `heartbeatIntervalSeconds` 5–30, `requestTimeoutSeconds` 1–30.
`serverAddress` muss der Adresse entsprechen, die in der Serverliste eingetragen ist (Port optional, Standard 25565);
leer lassen, um die Adresse aus `MINECRAFT_SERVER_ADDRESS` des Backends zu verwenden.
Bei ungültiger Konfiguration startet Minecraft normal, das Log enthält `[XadiaSend] Tracking is DISABLED` und die Gründe.

## 4. Lokale Entwicklung

### Backend

```bash
cd backend
python -m venv .venv && .venv/bin/pip install -r requirements-dev.txt     # Windows: .venv\Scripts\...
docker run -d --name xadiasend-dev-pg -e POSTGRES_USER=xadia -e POSTGRES_PASSWORD=xadia_test \
  -e POSTGRES_DB=xadiasend_test -p 127.0.0.1:55432:5432 postgres:17-alpine
export DATABASE_URL=postgresql+psycopg://xadia:xadia_test@127.0.0.1:55432/xadiasend_test
alembic upgrade head
uvicorn app.main:app --reload                       # http://127.0.0.1:8000/docs
```

### Tests

```bash
# Backend (PostgreSQL erforderlich; Tabellen werden geleert – nie gegen echte Daten!)
cd backend
export TEST_DATABASE_URL=postgresql+psycopg://xadia:xadia_test@127.0.0.1:55432/xadiasend_test
pytest -v
ruff check . && ruff format --check .
alembic check                                       # Modelle == Migrationen

# Mod (ohne Minecraft)
cd mod && ./gradlew test
```

### Echter Client-Integrationstest (Fabric Client Game Test)

Startet einen echten Minecraft-Client (Fenster) und einen unveränderten dedizierten Server
(Port 25599, Offline-Mode, Spieler `XadiaTester`). Szenario: Beitritt, vollständiger Statistik-Dump,
Block platzieren und abbauen, PvP-Todesnachricht, Tod und Respawn, periodischer Sync, Verbindungsende.

```bash
# 1. Backend lokal starten (z. B. Compose mit BACKEND_PORT=18000)
# 2. Token für die Offline-UUID von XadiaTester erzeugen:
docker compose exec backend python -m scripts.tokens create \
  --uuid efd0e458-964c-3cb2-bc66-9792d4899dcb --name XadiaTester --label gametest
# 3. Test ausführen
cd mod
XADIASEND_GAMETEST_TOKEN=<token> XADIASEND_GAMETEST_BACKEND=http://localhost:18000 ./gradlew runClientGameTest
# 4. Ergebnis prüfen
curl http://localhost:18000/api/v1/players/efd0e458-964c-3cb2-bc66-9792d4899dcb/statistics
```

Erwartet: `deaths = 1`, `minecraft:dirt` mit `mined ≥ 1`, `placed_estimated = 1`,
ein Kill gegen `GametestVictim`, eine beendete Session. Der Test braucht eine grafische Umgebung und läuft daher
nicht in GitHub Actions.

## 5. Manuelle Tests vor dem Einsatz

Nicht automatisiert prüfbar sind Szenarien mit mehreren echten Spielern und dem Produktivserver:

1. **Echter PvP-Kill**: Zwei Spieler mit Mod; Spieler A tötet B per Nahkampf, per Bogen und indirekt
   (Sturz nach Treffer). Erwartung: bei A drei Einträge unter `/players/{A}/kills`, `player_kill_count` von A
   steigt nach dem nächsten Sync um 3; bei B keine Kill-Einträge.
2. **Fremder Server / Einzelspieler**: Mit einem anderen Server und einer Einzelspielerwelt verbinden →
   Log zeigt „Not tracking this connection“, im Backend keine neue Session.
3. **Adressvarianten**: Server in der Liste als `PLAY.Example.com` und `play.example.com:25565` eintragen →
   beide werden erfasst.
4. **Verbindungsabbruch**: Netzwerk während des Spiels trennen → nach Wiederverbindung neue Session,
   alte Session endet, nichts doppelt.
5. **Backend offline**: Backend stoppen, spielen, Minecraft beenden, Backend starten, Minecraft starten →
   Log „Restored N pending item(s)“, Daten erscheinen im Backend. (Automatisiert per Game Test verifiziert,
   aber mit dem Produktivserver wiederholen.)
6. **Ungültiger Token**: falschen Token eintragen → Log-Warnung „Backend refused the API token“, Spiel läuft normal.
