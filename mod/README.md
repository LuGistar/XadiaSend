# XadiaSend – Fabric-Mod

Rein clientseitige Fabric-Mod für **Minecraft 26.3**. Sie liest die Statistiken des lokalen Spielers auf einem
konfigurierten Server (wie das Statistikmenü, ohne es zu öffnen) und überträgt sie an das XadiaSend-Backend.
Auf dem Minecraft-Server ist keine Installation nötig.

| | Version |
|---|---|
| Minecraft | 26.3 |
| Fabric Loader | ≥ 0.20.1 |
| Fabric API | 0.167.0+26.3 |
| Java | 25 |
| Fabric Loom / Gradle | 1.19.4 / 9.8.2 |

## Bauen

```bash
./gradlew build          # Windows: gradlew.bat build
```

Ergebnis: `build/libs/xadiasend-1.0.0.jar` (die `-sources.jar` wird nicht benötigt).

## Installation beim Spieler

1. Fabric Loader für Minecraft 26.3 installieren.
2. `fabric-api-0.167.0+26.3.jar` und `xadiasend-1.0.0.jar` nach `.minecraft/mods/` kopieren.
3. Fertig, wenn die JAR mit eingebautem Token gebaut wurde (`XADIASEND_DEFAULT_TOKEN`, siehe
   [Installation](../docs/installation.md#gemeinsamer-token-freundeskreis)): Backend-URL und Token sind
   eingebaut, die Serveradresse holt sich die Mod beim Start vom Backend.
4. Optional: in `config/xadiasend.json` (beim ersten Start angelegt) Werte überschreiben. **Leere Werte
   bedeuten „Standard“.** Beispiel mit allen Schlüsseln:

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

| Schlüssel | Bedeutung | Bereich |
|---|---|---|
| `enabled` | Tracking an/aus | – |
| `backendUrl` | Basis-URL des Backends (HTTPS empfohlen), Standard `https://backend.xadia.luluksa.de` | http(s)-URL |
| `apiToken` | persönlicher Token (Token-CLI); leer = in die JAR eingebauter gemeinsamer Token | – |
| `serverAddress` | Adresse wie in der Serverliste eingetragen, Port optional (Standard 25565); leer = vom Backend (`MINECRAFT_SERVER_ADDRESS`) | – |
| `syncIntervalSeconds` | Abstand der Statistik-Abfragen | 10–3600 |
| `heartbeatIntervalSeconds` | Abstand der Online-Heartbeats | 5–30 |
| `requestTimeoutSeconds` | HTTP-Timeout | 1–30 |
| `trackPlayerKills` | Namen getöteter Spieler aus Todesnachrichten erfassen | – |
| `debugLogging` | ausführliches Log (Tokens werden nie vollständig geloggt) | – |

Ungültige Werte bringen Minecraft nicht zum Absturz: Die Mod deaktiviert sich und schreibt die Gründe ins Log
(`[XadiaSend] Tracking is DISABLED`). Nicht gesendete Daten liegen in `.minecraft/xadiasend/pending-queue.json`
und werden nach dem nächsten Start übertragen. Die zuletzt vom Backend gemeldeten Einstellungen (Serveradresse,
Pause-Menü-Link) werden in `.minecraft/xadiasend/client-config.json` gemerkt, damit das Tracking auch startet,
wenn das Backend beim Spielstart kurz nicht erreichbar ist. Erreicht die Mod das Backend erst während einer
laufenden Verbindung, gilt die Adresse ab der nächsten Verbindung.

Hat das Backend `PAUSE_MENU_LINK_URL` (und optional `PAUSE_MENU_LINK_LABEL`) gesetzt, zeigt die Mod im
Pause-Menü (Esc) ganz unten am Rand einen Link; ein Klick öffnet ihn im Browser.

## Aufbau

```text
src/main/      Minecraft-unabhängiger Kern: Konfiguration, Adressnormalisierung, Statistik-Spiegel,
               Kill-Zuordnung, Platzierungs-Tracker, Session-Zustandsautomat, Warteschlange, HTTP, Retry
src/client/    Minecraft-Anbindung: Entrypoint, ClientTracker, DeathMessageParser, Mixins
src/test/      JUnit-Tests des Kerns (ohne Minecraft)
src/gametest/  echter Client-Integrationstest (wird nicht in die JAR gepackt)
```

Mixins: `ClientPacketListener.handleLogin/handleAwardStats`, `ClientLevel.handleBlockChangedAck`,
`BlockItem.place` sowie ein Accessor für den Block-Prediction-Handler.

## Tests

```bash
./gradlew test                     # Unit-Tests, ohne Minecraft
XADIASEND_GAMETEST_TOKEN=<token> XADIASEND_GAMETEST_BACKEND=http://localhost:18000 ./gradlew runClientGameTest
```

Der Client-Gametest startet einen echten Client und einen unveränderten dedizierten Server und braucht ein
laufendes Backend sowie eine grafische Umgebung. Details: [../docs/installation.md](../docs/installation.md).

Welche Daten exakt, geschätzt oder nur teilweise erfasst werden, steht in [../docs/limitations.md](../docs/limitations.md).

## Lizenz

CC0-1.0, siehe [LICENSE](LICENSE).
