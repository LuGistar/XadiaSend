package de.luluksa.xadiasend.net;

import java.util.Objects;

/**
 * A durable request waiting to be sent. The body is the final JSON text, so the queue does not need
 * to know the payload types and persisted items survive mod updates unchanged.
 *
 * <p>Fields are plain strings so that Gson can persist them without type adapters.</p>
 */
public final class QueueItem {
	public enum Kind {
		SESSION_START,
		SESSION_END,
		STATISTICS,
		KILL
		// PLACEMENTS was removed: such items persisted by older versions load with kind == null and are dropped.
	}

	private String id;
	private Kind kind;
	private String path;
	private String playerUuid;
	private String createdAt;
	private String body;

	@SuppressWarnings("unused") // used by Gson
	private QueueItem() {
	}

	public QueueItem(String id, Kind kind, String path, String playerUuid, String createdAt, String body) {
		this.id = Objects.requireNonNull(id);
		this.kind = Objects.requireNonNull(kind);
		this.path = Objects.requireNonNull(path);
		this.playerUuid = Objects.requireNonNull(playerUuid);
		this.createdAt = Objects.requireNonNull(createdAt);
		this.body = Objects.requireNonNull(body);
	}

	public String id() {
		return id;
	}

	public Kind kind() {
		return kind;
	}

	public String path() {
		return path;
	}

	public String playerUuid() {
		return playerUuid;
	}

	public String createdAt() {
		return createdAt;
	}

	public String body() {
		return body;
	}

	boolean isValid() {
		return id != null && kind != null && path != null && path.startsWith("/api/v1/") && playerUuid != null
				&& createdAt != null && body != null;
	}

	@Override
	public String toString() {
		return kind + "[" + id + "]";
	}
}
