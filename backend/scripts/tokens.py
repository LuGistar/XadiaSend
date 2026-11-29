"""Token management CLI.

Usage (inside the backend directory or container):

    python -m scripts.tokens create --uuid <player-uuid> --name <player-name> [--label "PC"]
    python -m scripts.tokens list [--uuid <player-uuid>]
    python -m scripts.tokens disable --id <token-id>
    python -m scripts.tokens enable --id <token-id>

``create`` prints the plain token exactly once; only its SHA-256 hash is stored.
The UUID must be the one the Minecraft client uses for the player on the tracked server
(online-mode servers: the Mojang/Microsoft account UUID).
"""

import argparse
import sys
import uuid

from sqlalchemy import select
from sqlalchemy.orm import Session

from app.database import get_token_session_factory
from app.models import ApiToken, Player
from app.services.auth import generate_token, hash_token, token_display_prefix
from app.services.players import upsert_player


def _now(db: Session):
    from sqlalchemy import func

    return db.scalar(select(func.now()))


def create_token(db: Session, player_uuid: uuid.UUID, name: str, label: str | None) -> tuple[ApiToken, str]:
    upsert_player(db, player_uuid, name, _now(db))
    token = generate_token()
    api_token = ApiToken(
        player_uuid=player_uuid, token_hash=hash_token(token), token_prefix=token_display_prefix(token), label=label
    )
    db.add(api_token)
    db.commit()
    return api_token, token


def set_enabled(db: Session, token_id: int, enabled: bool) -> ApiToken | None:
    api_token = db.get(ApiToken, token_id)
    if api_token is None:
        return None
    api_token.enabled = enabled
    db.commit()
    return api_token


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m scripts.tokens", description="Manage XadiaSend API tokens")
    sub = parser.add_subparsers(dest="command", required=True)

    create = sub.add_parser("create", help="Create a token for a player (registers the player if needed)")
    create.add_argument("--uuid", required=True, type=uuid.UUID, help="Minecraft player UUID")
    create.add_argument("--name", required=True, help="Current Minecraft player name")
    create.add_argument("--label", help="Optional note, e.g. the device")

    listing = sub.add_parser("list", help="List tokens (never shows the secret)")
    listing.add_argument("--uuid", type=uuid.UUID, help="Only tokens of this player")

    for command in ("disable", "enable"):
        p = sub.add_parser(command, help=f"{command.capitalize()} a token")
        p.add_argument("--id", required=True, type=int, help="Token id from 'list'")

    args = parser.parse_args(argv)
    with get_token_session_factory()() as db:
        if args.command == "create":
            name = args.name.strip()
            if not 1 <= len(name) <= 64:
                parser.error("--name must be 1-64 characters")
            api_token, token = create_token(db, args.uuid, name, args.label)
            print(f"Created token id={api_token.id} for {name} ({args.uuid})")
            print('Store this token in the player\'s config/xadiasend.json ("apiToken"). It is shown only once:')
            print(token)
            return 0
        if args.command == "list":
            stmt = select(ApiToken, Player.name).join(Player, Player.uuid == ApiToken.player_uuid).order_by(ApiToken.id)
            if args.uuid:
                stmt = stmt.where(ApiToken.player_uuid == args.uuid)
            rows = db.execute(stmt).all()
            if not rows:
                print("No tokens.")
            for api_token, name in rows:
                state = "enabled " if api_token.enabled else "disabled"
                last_used = api_token.last_used_at.isoformat() if api_token.last_used_at else "never"
                print(
                    f"id={api_token.id:<4} {state} {api_token.token_prefix}...  player={name} ({api_token.player_uuid})"
                    f"  label={api_token.label or '-'}  created={api_token.created_at.isoformat()}"
                    f"  last_used={last_used}"
                )
            return 0
        api_token = set_enabled(db, args.id, args.command == "enable")
        if api_token is None:
            print(f"Token id={args.id} not found", file=sys.stderr)
            return 1
        print(f"Token id={api_token.id} ({api_token.token_prefix}...) is now {args.command}d")
        return 0


if __name__ == "__main__":
    sys.exit(main())
