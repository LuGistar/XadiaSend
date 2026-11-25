package de.luluksa.xadiasend.net;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bounded, persistent FIFO of durable requests.
 *
 * <ul>
 *   <li>Statistics snapshots are coalesced: enqueuing a snapshot removes older pending snapshots of the
 *       same player, so only the newest complete snapshot is transmitted.</li>
 *   <li>Kill events are never coalesced. When the queue is full, the oldest non-kill item is dropped
 *       first; kill events are only dropped if the queue consists of kill events only.</li>
 *   <li>Every change is written atomically to disk (by the caller's thread – the sync worker),
 *       so pending items survive a Minecraft restart.</li>
 * </ul>
 * Thread-safe.
 */
public final class OutboundQueue {
	private static final Logger LOG = LoggerFactory.getLogger("XadiaSend");
	private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
	public static final int DEFAULT_CAPACITY = 1000;

	private final Path file;
	private final int capacity;
	private final LinkedList<QueueItem> items = new LinkedList<>();
	/** Serialises file writes (worker thread and shutdown may both persist). */
	private final Object fileLock = new Object();
	private boolean dirty;

	public OutboundQueue(Path file, int capacity) {
		this.file = file;
		this.capacity = capacity;
	}

	/** Loads persisted items; a corrupt file is moved aside instead of crashing. */
	public synchronized int load() {
		if (file == null || Files.notExists(file)) {
			return 0;
		}
		try {
			List<QueueItem> loaded = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8),
					new TypeToken<List<QueueItem>>() { }.getType());
			int count = 0;
			if (loaded != null) {
				for (QueueItem item : loaded) {
					if (item != null && item.isValid()) {
						items.add(item);
						count++;
					}
				}
			}
			trimToCapacity();
			return count;
		} catch (IOException | JsonParseException e) {
			Path broken = file.resolveSibling(file.getFileName() + ".corrupt");
			LOG.warn("[XadiaSend] Pending queue file {} is unreadable ({}); moved to {}", file, e.getMessage(), broken);
			try {
				Files.move(file, broken, StandardCopyOption.REPLACE_EXISTING);
			} catch (IOException moveError) {
				LOG.warn("[XadiaSend] Could not move corrupt queue file: {}", moveError.getMessage());
			}
			return 0;
		}
	}

	public synchronized void add(QueueItem item) {
		if (item.kind() == QueueItem.Kind.STATISTICS) {
			items.removeIf(existing -> existing.kind() == QueueItem.Kind.STATISTICS
					&& existing.playerUuid().equals(item.playerUuid()));
		}
		items.add(item);
		trimToCapacity();
		dirty = true;
		notifyAll();
	}

	public synchronized Optional<QueueItem> peek() {
		return Optional.ofNullable(items.peekFirst());
	}

	/** Removes the item with the given id (no-op if it was already coalesced away). */
	public synchronized void remove(QueueItem item) {
		if (items.removeIf(existing -> existing.id().equals(item.id()))) {
			dirty = true;
		}
	}

	/** True if a session start or end is waiting (heartbeats must not overtake it). */
	public synchronized boolean containsSessionLifecycle() {
		return items.stream().anyMatch(i -> i.kind() == QueueItem.Kind.SESSION_START || i.kind() == QueueItem.Kind.SESSION_END);
	}

	public synchronized int size() {
		return items.size();
	}

	public synchronized List<QueueItem> snapshot() {
		return List.copyOf(items);
	}

	/** Writes the queue to disk if it changed since the last write. Never throws. */
	public void persistIfDirty() {
		synchronized (fileLock) {
			writeIfDirty();
		}
	}

	private void writeIfDirty() {
		List<QueueItem> copy;
		synchronized (this) {
			if (!dirty || file == null) {
				return;
			}
			copy = new ArrayList<>(items);
			dirty = false;
		}
		try {
			Files.createDirectories(file.getParent());
			Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
			Files.writeString(tmp, GSON.toJson(copy), StandardCharsets.UTF_8);
			try {
				Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
			}
		} catch (IOException e) {
			synchronized (this) {
				dirty = true;
			}
			LOG.warn("[XadiaSend] Could not persist pending queue to {}: {}", file, e.getMessage());
		}
	}

	private void trimToCapacity() {
		while (items.size() > capacity) {
			QueueItem dropped = null;
			for (Iterator<QueueItem> it = items.iterator(); it.hasNext(); ) {
				QueueItem candidate = it.next();
				if (candidate.kind() != QueueItem.Kind.KILL) {
					it.remove();
					dropped = candidate;
					break;
				}
			}
			if (dropped == null) {
				dropped = items.removeFirst();
			}
			LOG.warn("[XadiaSend] Pending queue full ({} items); dropped oldest item {}", capacity, dropped);
		}
	}
}
