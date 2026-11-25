# Architektur

```text
┌──────────────────────── Minecraft-Client (Fabric) ────────────────────────┐
│ Mixins / Fabric-Events (Client-Thread)                                     │
│   handleLogin ─► Statistik-Spiegel zurücksetzen                            │
│   JOIN/DISCONNECT ─► SessionManager (Start/Ende)                           │
│   END_CLIENT_TICK ─► Heartbeat, REQUEST_STATS (wie Statistikmenü)          │
│   handleAwardStats ─► NativeStatsStore ─► unveränderlicher StatsSnapshot   │
│   Chat (GAME) ─► DeathMessageParser ─► KillAttribution ─► KillEvent        │
│   BlockItem.place + BlockChangedAck ─► PlacementTracker ─► PlacementBatch  │
│                         │ (nur unveränderliche Werte / JSON-Text)          │
│                         ▼                                                  │
│   OutboundQueue (begrenzt, persistiert)   SyncWorker (1 Hintergrundthread) │
└───────────────────────────────────────────────┬────────────────────────────┘
                                                │ HTTPS, Bearer-Token
                                                ▼
┌──────────── FastAPI (Docker) ────────────┐     ┌──────── PostgreSQL ────────┐
│ /api/v1 Schreib-Endpunkte (Token)        │ ──► │ players, block_statistics, │
│ /api/v1 Lese-Endpunkte (öffentlich)      │ ◄── │ mob_statistics, player_*,  │
│ /health                                  │     │ api_tokens, placement_*    │
└──────────────────────────────────────────┘     └────────────────────────────┘
                     ▲ Lesend: Website (CORS)
```

## Mod

### Source-Sets

* `src/main` – Minecraft-unabhängiger Kern (Konfiguration, Adressnormalisierung, Statistik-Spiegel,
  Kill-Zuordnung, Platzierungs-Tracker, Session-Zustandsautomat, Warteschlange, HTTP, Retry). Vollständig mit
  JUnit testbar (`src/test`).
* `src/client` – Minecraft-Anbindung: Entrypoint `XadiaSendClient`, `ClientTracker`, `DeathMessageParser`, Mixins.
* `src/gametest` – echter Client-Integrationstest (Fabric Client Game Test API), wird nicht in die JAR gepackt.

### Statistiken

1. `ClientPacketListener.handleLogin` (TAIL): Spiegel leeren, prüfen ob konfigurierter Server.
2. Session-Start: sofort `ServerboundClientCommandPacket(REQUEST_STATS)` – dasselbe Paket, das das
   Statistikmenü sendet, ohne das Menü zu öffnen.
3. `handleAwardStats` (TAIL, nur Client-Thread): Werte (`Stat` → Registry-ID) in den Spiegel übernehmen.
   Das erste Paket nach dem Login enthält alle Werte → Spiegel „vollständig“.
4. Nach jedem Paket wird ein unveränderlicher `StatsSnapshot` erzeugt und als JSON in die Warteschlange gelegt.
   Ältere, noch nicht gesendete Snapshots desselben Spielers werden ersetzt.
5. Alle `syncIntervalSeconds` erneut `REQUEST_STATS`; beim Verlassen wird der letzte vollständige Stand gesendet.

Der Spiegel gehört der Mod (nicht `LocalPlayer.getStats()`), damit Respawns/Dimensionswechsel keinen Einfluss
haben. Unvollständige Daten werden nie übertragen.

### Netzwerk

* Ein einziger Daemon-Thread `XadiaSend-Sync` sendet genau eine Anfrage gleichzeitig (`java.net.http.HttpClient`,
  Timeout aus der Konfiguration). Der Minecraft-Thread blockiert nie.
* Reihenfolge: neuester Heartbeat (nicht persistiert), danach FIFO der persistierten Warteschlange.
* Reihenfolge-Ausnahme: Der Heartbeat wartet, solange ein Session-Start/-Ende in der Warteschlange steht,
  damit ein Rückstau in der richtigen Reihenfolge ankommt.
* Ergebnisbehandlung: `2xx`/`409` erledigt; verworfen wird nur bei strukturierten Backend-Fehlern
  (`400`/`422`, `403 player_mismatch`); `401`/sonstige `403`/`3xx` behalten und alle 60 s erneut versuchen;
  alles andere (`404` vom Proxy, `408`, `429`, `5xx`, Netzwerkfehler) mit Backoff 5 → 10 → 20 → 40 → 60 s.
* Warteschlange: max. 1000 Einträge, Datei `<.minecraft>/xadiasend/pending-queue.json`, atomar geschrieben.
  Bei Überlauf werden zuerst die ältesten Nicht-Kill-Einträge verworfen. Beim Start wird die Datei geladen.
* Beim Beenden von Minecraft: Session beenden, laufende Anfrage abwarten (max. Timeout + 1 s), Rest speichern.

### Sessions

`SessionManager` (IDLE ↔ ACTIVE). Jede Session hat eine zufällige UUID. Alle Daten tragen Session-ID und
Spieler-UUID der Session, in der sie entstanden sind – auch wenn sie erst nach einem Neustart übertragen werden.

## Backend

* `app/api` – Router (`write.py` für die Mod, `read.py` für die Website), Abhängigkeiten, Fehlerformat.
* `app/services` – Geschäftslogik; jede Schreiboperation ist eine Transaktion und sperrt die Spielerzeile
  (`SELECT … FOR UPDATE`), damit gleichzeitige Snapshots desselben Spielers serialisiert werden.
* `app/models` – SQLAlchemy-2.x-Modelle; das Schema gehört ausschließlich Alembic (`migrations/`).
* `scripts/tokens.py` – CLI für Tokens.

### Kernregeln

| Regel | Umsetzung |
|---|---|
| Absolute Werte, keine Addition | Upsert `ON CONFLICT DO UPDATE SET x = excluded.x` |
| Legitime Resets | Snapshot ersetzt alles; fehlende Schlüssel → 0 |
| Keine veralteten Überschreibungen | `captured_at < statistics_captured_at` → `409 stale_snapshot` |
| Doppelte PvP-Events | PK `event_id`, `ON CONFLICT DO NOTHING` |
| Bestätigte Platzierungen genau einmal | `placement_batches.batch_id` als Deduplizierung, gleiche Transaktion |
| Alte Session beendet keine neue | Ende/Heartbeat betreffen nur ihre `session_id`; Start schließt nur *ältere* offene Sessions |
| Online-Status | offene Session mit `last_heartbeat ≥ now − 45 s` (Serverzeit) |

## Eigenständig getroffene Architekturentscheidungen

1. **Template-Verschiebung**: Das vorhandene Fabric-Template lag unter `mod/xadiasend/` und wurde nach `mod/`
   verschoben, um der geforderten Struktur zu entsprechen. Beispiel-Mixins/Entrypoints wurden entfernt.
2. **Kern in `src/main`, Glue in `src/client`** (Loom `splitEnvironmentSourceSets`), damit die Logik ohne
   Minecraft testbar ist. Die Mod ist trotzdem `environment: client`.
3. **Loom 1.19.4 statt `1.19-SNAPSHOT`** für reproduzierbare Builds.
4. **Zusätzlicher Endpunkt** `POST /api/v1/events/placements` und Spalte `placed_confirmed_count`, damit
   bestätigte Platzierungen getrennt von geschätzten bleiben.
5. **Zusätzliche Spalten** `players.statistics_captured_at` (Staleness), `player_kills.session_id`,
   `player_kills.death_message_key`, `api_tokens.token_prefix/label/last_used_at`, Tabelle `placement_batches`.
6. **Staleness über `captured_at`** statt pauschaler MAX-Logik.
7. **Heartbeat legt unbekannte Sessions an**, da der Session-Start bei Backend-Ausfall noch in der
   Warteschlange stehen kann, Heartbeats aber nicht persistiert werden.
8. **Token-CLI legt den Spieler an** (Fremdschlüssel `api_tokens.player_uuid → players.uuid`).
9. **SHA-256 statt bcrypt** für Tokens: Tokens sind 256-Bit-Zufallswerte; ein schneller Hash erlaubt indizierte Suche.
10. **Synchrones SQLAlchemy mit psycopg 3**; FastAPI führt synchrone Endpunkte im Threadpool aus – einfacher als async.
11. **Migrationen als eigener Compose-Service `migrate`** (einmalig, `service_completed_successfully`),
    nicht beim App-Start.
12. **Traefik als optionales Override** (`docker-compose.traefik.yml`), damit `docker compose up -d --build`
    auch ohne vorhandenes externes Netzwerk funktioniert.
13. **`minecraft:player` in `mob_statistics`** wird gespeichert (so liefert es Minecraft), aber aus Mob-Ranglisten
    ausgeschlossen.
14. **Lizenz**: Die vom Template stammende CC0-Lizenz wurde beibehalten.
