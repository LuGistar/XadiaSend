# Bekannte technische Einschränkungen

XadiaSend ist bewusst **rein clientseitig**. Der Minecraft-Server bleibt unverändert; alle Daten stammen
aus dem, was ein normaler Vanilla-Client vom Server empfängt. Daraus ergeben sich die folgenden Grenzen.

## Übersicht: Genauigkeit der erfassten Daten

| Information | Quelle | Genauigkeit |
|---|---|---|
| Spielername, UUID | Lokaler Spieler (`player.getUUID()`, GameProfile) | exakt |
| Spielzeit | Native Statistik `minecraft:play_time` (Ticks) | **exakt**, inkl. historischer Werte |
| Abgebaute Blöcke pro Typ | Native Statistik `minecraft:mined` | **exakt**, inkl. historischer Werte |
| Getötete Mobs pro Typ | Native Statistik `minecraft:killed` | **exakt**, inkl. historischer Werte |
| Player Kills (Summe) | Native Statistik `minecraft:player_kills` | **exakt**, inkl. historischer Werte |
| Tode | Native Statistik `minecraft:deaths` | **exakt**, inkl. historischer Werte |
| Platzierte Blöcke (`placed_estimated`) | Native Statistik `minecraft:used` der Block-Items | **Schätzung**, inkl. historischer Werte |
| Platzierte Blöcke (`placed_confirmed`) | Eigene Erkennung serverbestätigter Platzierungen | exakt, **nur seit Installation** der Mod |
| Namen getöteter Spieler | Todesnachrichten im Chat | **teilweise**, nur seit Installation, siehe unten |
| Online-Status | Heartbeats der Mod | nur Spieler **mit** Mod |
| Sessions | Beitritt/Verlassen, von der Mod gemeldet | nur seit Installation |

## Native Statistiken

* Minecraft speichert Statistiken als 32-Bit-Integer. Werte über 2 147 483 647 kann der Server nicht liefern.
* Der Vanilla-Server schickt beim ersten `REQUEST_STATS` nach dem Login **alle** Statistiken
  (`PlayerList.placeNewPlayer` → `ServerStatsCounter.markAllDirty`), danach nur geänderte Werte.
  Die Mod spiegelt diese Werte und überträgt erst, wenn der erste vollständige Datensatz empfangen wurde.
* Proxies mit mehreren Backend-Servern (Velocity/BungeeCord) halten getrennte Statistikdateien pro Backend.
  XadiaSend geht davon aus, dass die konfigurierte Adresse **eine** Welt mit **einem** Statistikstand ist.
  Ein Wechsel zwischen Backends hinter derselben Adresse führt zu einem Statistikstand des jeweils
  aktuellen Backends (absolute Werte, kein Mischen).
* Server-Plugins/Mods, die Statistiken verändern oder `REQUEST_STATS` nicht beantworten, werden nicht unterstützt.
* Veraltete Snapshots werden über `captured_at` (Client-Uhr) erkannt. Springt die Uhr eines Clients stark
  zurück, werden dessen neue Snapshots als veraltet abgelehnt, bis die Uhr den gespeicherten Zeitpunkt wieder
  erreicht. Zeitstempel in der Zukunft werden auf die Serverzeit begrenzt (nicht abgelehnt).
* Spielt jemand mit **zwei Clients gleichzeitig** mit demselben Account (nicht möglich auf Online-Mode-Servern),
  gewinnt jeweils der neueste Snapshot.

## Platzierte Blöcke

### Geschätzte Werte (`placed_estimated`, in der API `top_blocks_placed`)

Minecraft besitzt keine Statistik „platzierte Blöcke“. Die beste vorhandene Näherung ist
`minecraft:used` für Block-Items: Der Server erhöht sie in `ItemStack.useOn`, wenn die Item-Interaktion
erfolgreich war – für Block-Items ist das die erfolgreiche Platzierung. Die Mod rechnet das Item auf den
Block um, den es platziert (`BlockItem.getBlock()`), z. B. `minecraft:redstone` → `minecraft:redstone_wire`,
`minecraft:wheat_seeds` → `minecraft:wheat`, `minecraft:torch` (auch an Wänden) → `minecraft:torch`.

Abweichungen:

* Blöcke, die nicht über ein Block-Item entstehen (Wasser/Lava aus Eimern, Feuer, Schnee durch Wetter,
  Blöcke aus Dispensern), sind nicht enthalten.
* Mehrteilige Blöcke (Betten, Türen, hohe Pflanzen) zählen einmal pro Platzierung.
* Interaktionen, die ein Block-Item auf andere Weise „verwenden“ (z. B. Kerze auf Kuchen), können je nach
  Implementierung mitgezählt werden oder nicht.
* Modifizierte Block-Items werden unterstützt, wenn sie von `BlockItem` erben.

Deshalb ist der Wert in der API mit `top_blocks_placed_is_estimate: true` gekennzeichnet.

### Bestätigte Platzierungen (`placed_confirmed`)

Die Mod erkennt eigene Platzierungen über die Vorhersage des Clients: `BlockItem.place` liefert auf dem Client
einen Erfolg innerhalb von `MultiPlayerGameMode.startPrediction`, die Sequenznummer wird gemerkt. Erst wenn der
Server diese Sequenz mit `ClientboundBlockChangedAckPacket` bestätigt hat (Korrekturen für abgelehnte
Platzierungen werden vorher angewendet) und an der Position immer noch der vorhergesagte Block steht, wird die
Platzierung gezählt. Damit werden fehlgeschlagene Versuche, abgelehnte Aktionen (Spawnschutz, fehlende Rechte,
Anti-Cheat) und fremde Platzierungen nicht gezählt, jede Vorhersage wird höchstens einmal gezählt.

Grenzen:

* Nur Platzierungen, die die Mod gesehen hat (seit Installation, nur auf dem konfigurierten Server).
* Wird der Block in derselben Server-Tick-Spanne vor dem Ack durch etwas anderes ersetzt, wird die Platzierung
  nicht gezählt.
* Bestätigte Platzierungen werden als Inkremente in Batches mit eindeutiger `batch_id` übertragen. Sie werden
  **nie** zu den geschätzten Werten addiert – die nativen Werte enthalten neue Platzierungen bereits.
* Die `batch_id`s merkt sich das Backend nur 30 Tage (damit die Tabelle nicht endlos wächst). Ein Batch, der
  länger als 30 Tage in der Warteschlange eines Clients lag, wird deshalb verworfen statt doppelt gezählt.

## Namen getöteter Spieler (PvP)

Der Killer bekommt in Vanilla **kein** spezielles Paket (`ClientboundPlayerCombatKillPacket` erhält nur das
Opfer). Einzige clientseitige Quelle ist die öffentliche Todesnachricht. Die Mod wertet sie
**sprachunabhängig** aus – ohne reguläre Ausdrücke auf Text:

* Die Nachricht muss eine `translatable`-Komponente mit Schlüssel `death.*` sein.
* Argument 0 muss eine Entität vom Typ `minecraft:player` sein (Hover-Event `show_entity`, das Vanilla jedem
  Entitätsnamen hinzufügt) und darf nicht der lokale Spieler sein.
* Ein weiteres Argument muss per `show_entity` die UUID des lokalen Spielers tragen. Das deckt Nahkampf
  (`death.attack.player`), Projektile (`death.attack.arrow`, `…trident`, `…fireball`), Varianten mit Item
  (`….item`) und indirekte Tode „während des Kampfes“ (`death.fell.assist`, `death.attack.explosion.player`,
  `death.attack.lava.player` usw.) ab.
* Der Name wird aus der Tab-Liste (Profilname, ohne Team-Präfix) gelesen, sonst aus dem Hover-Event.

Grenzen:

* Funktioniert nur, wenn der Server Todesnachrichten sendet (Gamerule `show_death_messages`, Team-Option
  `deathMessageVisibility`) und Plugins das Vanilla-Format (inkl. Hover-Events) nicht ersetzen.
* Kills, bei denen Minecraft den lokalen Spieler nicht als Verursacher nennt, werden nicht zugeordnet.
* Kills vor der Installation der Mod oder während der Client nicht lief, können nicht rekonstruiert werden.
  Deshalb gilt: `player_kill_count` (nativ) ≥ `tracked_player_kill_count`; die Differenz wird als
  `untracked_player_kill_count` ausgegeben. Es werden **keine** Namen erfunden.
* Ein Server (oder Spieler mit Befehlsrechten) kann Nachrichten im Vanilla-Format fälschen (`/tellraw`).
  Manipulationssicherheit ist ausdrücklich kein Ziel.

## Server-Erkennung

* Verglichen wird die Adresse, die der Spieler in der Serverliste/Direktverbindung eingegeben hat – nicht die
  per SRV/DNS aufgelöste. `play.example.org`, `PLAY.example.org.` und `play.example.org:25565` sind gleich.
  Wer sich über eine andere Adresse (z. B. die IP) verbindet, wird nicht erfasst.
* LAN-Welten, Realms und Einzelspielerwelten werden nie erfasst.

## Online-Status

Der Online-Status basiert nur auf Heartbeats der Mod (alle 15 s, offline nach 45 s ohne Heartbeat). Spieler
ohne Mod erscheinen nie als online. Ein Absturz des Clients beendet die Session nicht explizit; sie läuft nach
45 s ab (`left_at` bleibt leer, bis eine neuere Session sie schließt).

## Sicherheit

* Ein Token pro Spieler, gespeichert als SHA-256-Hash. Wer den Token kennt, kann Daten für diesen Spieler senden.
* Optionaler gemeinsamer Token (`SHARED_API_TOKEN`, in die Mod-JAR eingebaut): Wer die JAR hat, kann den Token
  auslesen und Daten für **beliebige** Spieler-UUIDs senden. Nur sinnvoll, wenn die JAR bewusst und nur an
  Vertraute weitergegeben wird; bei Verdacht Token wechseln und Mod neu bauen.
* Clientseitige Daten können von einem modifizierten Client beliebig verfälscht werden. Das ist für den
  privaten Einsatz im Freundeskreis akzeptiert.
* Ist eine Offline-Mode-Welt konfiguriert, ist die UUID die Offline-UUID (`OfflinePlayer:<Name>`), nicht die
  Mojang-UUID. Der Token muss für die UUID registriert werden, die der Client auf dem Server hat.
