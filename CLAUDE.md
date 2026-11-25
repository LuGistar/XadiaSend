# CLAUDE.md – XadiaSend

Monorepo: client-only Fabric mod (`mod/`) + FastAPI/PostgreSQL backend (`backend/`). Both are built and
deployed independently. The JSON contract between them is `docs/api.md` – change it first, then both sides.

## Commands

```bash
# Mod (JDK 25)
cd mod && ./gradlew build                 # compile + JUnit tests, JAR in build/libs/
cd mod && ./gradlew test
cd mod && XADIASEND_GAMETEST_TOKEN=… ./gradlew runClientGameTest   # real client + dedicated server, needs a display and a backend

# Backend (Python 3.13)
cd backend && pip install -r requirements-dev.txt
export TEST_DATABASE_URL=postgresql+psycopg://xadia:xadia_test@127.0.0.1:55432/xadiasend_test   # disposable DB, tables get truncated
pytest -v
ruff check . && ruff format --check .
DATABASE_URL=… alembic upgrade head && alembic check       # migrations must match models
alembic revision -m "…"                                     # new migration (hand-written, check with alembic check)
python -m scripts.tokens create --uuid … --name …

# Deployment
docker compose up -d --build              # db + one-shot migrate + backend
```

## Mod conventions

* Minecraft 26.x is **unobfuscated**: use Mojang names (`Identifier`, `ClientPacketListener`, `BuiltInRegistries`),
  no `mappings` dependency, no Yarn names. Verify signatures with `javap` against the Loom cache
  (`mod/.gradle/loom-cache/minecraftMaven/...`) before using an API.
* `src/main` must stay free of Minecraft imports (Gson/SLF4J are fine) – it is unit-tested in `src/test`.
  Minecraft glue lives in `src/client`. `src/gametest` is the client game test.
* All tracker state is touched only on the client thread. Hand data to the `XadiaSend-Sync` thread only as
  immutable records / JSON strings via `Outbox` → `OutboundQueue`.
* Mixins inject at `TAIL`/`RETURN` of packet handlers (after `ensureRunningOnSameThread`). `defaultRequire = 1`:
  a wrong target crashes on class load, so run the game test after changing mixins.
* Never send incomplete statistics: `NativeStatsStore` is complete only after the first award-stats packet
  following a login packet.
* Never log tokens in full (`TokenMask`). Never let exceptions escape into Minecraft.
* Logging prefix `[XadiaSend]`, logger name `XadiaSend`. Tabs for indentation.

## Backend conventions

* Schema changes only through Alembic migrations; the app never creates tables.
* Services take `db` and an explicit `now` and commit themselves; the request clock is the `get_now` dependency
  (overridden in tests).
* Write services lock the player row (`lock_player`) to serialise concurrent writes of one player.
* Statistics snapshots replace stored native values (absolute, missing → 0/row deleted); stale snapshots → 409.
  Placed blocks come only from the native statistics; `/events/placements` is a no-op kept for old mod versions.
* Errors use `ApiError` → `{"error": {"code", "message", "details"}}`.
* Ruff (line length 120) must pass; tests run against PostgreSQL, never only SQLite.

## Architecture decisions

See `docs/architecture.md` (section "Eigenständig getroffene Architekturentscheidungen") and
`docs/limitations.md` for what is exact, estimated, or partial.
