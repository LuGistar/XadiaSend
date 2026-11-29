"""Minecraft server identity, using the address entered in the client."""

from hashlib import sha256


def normalize_server_address(raw: str) -> str:
    value = raw.strip().lower()
    if not value or "/" in value or any(char.isspace() for char in value):
        raise ValueError("Expected a Minecraft server address (host[:port])")

    port_text = None
    if value.startswith("["):
        host, closing, suffix = value[1:].partition("]")
        if not closing or (suffix and not suffix.startswith(":")):
            raise ValueError("Invalid bracketed Minecraft server address")
        if suffix:
            port_text = suffix[1:]
    elif value.count(":") == 1:
        host, port_text = value.split(":")
    else:
        host = value

    host = host.rstrip(".")
    if not host:
        raise ValueError("Minecraft server address requires a host")
    port = 25565
    if port_text is not None:
        digits = port_text.removeprefix("+")
        if not digits.isascii() or not digits.isdigit():
            raise ValueError("Minecraft server port must be an integer")
        port = int(port_text)
        if not 1 <= port <= 65535:
            raise ValueError("Minecraft server port must be between 1 and 65535")
    if ":" in host:
        host = f"[{host}]"
    return f"{host}:{port}"


def statistics_schema(address: str) -> str:
    # PostgreSQL identifiers are capped at 63 bytes. The address itself is never interpolated into SQL.
    digest = sha256(normalize_server_address(address).encode()).hexdigest()
    return f"xadia_{digest[:57]}"
