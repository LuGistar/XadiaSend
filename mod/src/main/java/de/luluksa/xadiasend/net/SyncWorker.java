package de.luluksa.xadiasend.net;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Single background thread that transmits requests one at a time (never on the Minecraft thread).
 *
 * <p>Order of work: the latest heartbeat (if any) first, then the durable {@link OutboundQueue} in FIFO
 * order. Heartbeats are not persisted – only the newest one is kept. Failures back off exponentially
 * (5 s … 60 s, see {@link RetryPolicy}); the failed item stays at the head of the queue.</p>
 */
public final class SyncWorker {
	private static final Logger LOG = LoggerFactory.getLogger("XadiaSend");
	private static final long IDLE_WAIT_MILLIS = 1000;

	private final OutboundQueue queue;
	private final BackendTransport transport;
	private final Clock clock;
	private final Object lock = new Object();
	private Thread thread;
	private volatile boolean running;
	private volatile boolean debug;

	// Guarded by lock.
	private PendingHeartbeat heartbeat;
	private int consecutiveFailures;
	private Instant nextAttempt = Instant.EPOCH;
	private boolean authProblemLogged;
	private boolean offlineLogged;

	private record PendingHeartbeat(String body) {
	}

	/** Result of one {@link #step()} – exposed for tests. */
	public enum StepResult {
		IDLE,
		BACKING_OFF,
		SENT,
		FAILED
	}

	public SyncWorker(OutboundQueue queue, BackendTransport transport, Clock clock) {
		this.queue = queue;
		this.transport = transport;
		this.clock = clock;
	}

	public void setDebug(boolean debug) {
		this.debug = debug;
	}

	public void start() {
		running = true;
		thread = new Thread(this::run, "XadiaSend-Sync");
		thread.setDaemon(true);
		thread.start();
	}

	/** Replaces the pending heartbeat with a newer one. */
	public void offerHeartbeat(String body) {
		synchronized (lock) {
			heartbeat = new PendingHeartbeat(body);
			lock.notifyAll();
		}
	}

	/** Drops a pending heartbeat (e.g. after the session ended). */
	public void clearHeartbeat() {
		synchronized (lock) {
			heartbeat = null;
		}
	}

	/** Wakes the worker after new durable items were queued. */
	public void wake() {
		synchronized (lock) {
			lock.notifyAll();
		}
	}

	/**
	 * Stops the thread. The request in flight (bounded by the HTTP timeout) is allowed to finish;
	 * remaining items stay in the persisted queue for the next start.
	 */
	public void shutdown(Duration maxWait) {
		running = false;
		wake();
		if (thread != null) {
			try {
				thread.join(maxWait.toMillis());
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			if (thread.isAlive()) {
				thread.interrupt();
			}
		}
		queue.persistIfDirty();
	}

	private void run() {
		LOG.info("[XadiaSend] Sync worker started ({} pending item(s))", queue.size());
		while (running) {
			StepResult result;
			try {
				result = step();
			} catch (RuntimeException e) {
				LOG.error("[XadiaSend] Unexpected error in sync worker", e);
				result = StepResult.FAILED;
			}
			queue.persistIfDirty();
			if (result == StepResult.SENT) {
				continue;
			}
			waitForWork();
		}
		queue.persistIfDirty();
		LOG.info("[XadiaSend] Sync worker stopped ({} pending item(s) saved)", queue.size());
	}

	private void waitForWork() {
		synchronized (lock) {
			if (!running) {
				return;
			}
			long millis = IDLE_WAIT_MILLIS;
			Duration untilRetry = Duration.between(clock.instant(), nextAttempt);
			if (!untilRetry.isNegative() && !untilRetry.isZero()) {
				millis = Math.max(1, Math.min(untilRetry.toMillis(), IDLE_WAIT_MILLIS));
			}
			try {
				lock.wait(millis);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				running = false;
			}
		}
	}

	/** Attempts at most one request. Package-visible logic, public for tests. */
	public StepResult step() {
		String path;
		String body;
		QueueItem item = null;
		PendingHeartbeat hb;
		synchronized (lock) {
			if (clock.instant().isBefore(nextAttempt)) {
				return StepResult.BACKING_OFF;
			}
			hb = heartbeat;
		}
		// The heartbeat may only overtake the queue if no session start/end is waiting; otherwise a backlog
		// would reach the backend out of order (heartbeat creating a session before its real start).
		if (hb != null && !queue.containsSessionLifecycle()) {
			path = ApiPayloads.SESSION_HEARTBEAT;
			body = hb.body();
		} else {
			Optional<QueueItem> head = queue.peek();
			if (head.isEmpty()) {
				return StepResult.IDLE;
			}
			hb = null;
			item = head.get();
			path = item.path();
			body = item.body();
		}
		String what = item == null ? "heartbeat" : item.toString();

		BackendTransport.Response response;
		try {
			response = transport.post(path, body);
		} catch (IOException e) {
			return failed(what, "network error: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()), false);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			running = false;
			return StepResult.FAILED;
		}

		RetryPolicy.Outcome outcome = RetryPolicy.classify(response.status(), response.body());
		switch (outcome) {
			case DONE, DROP -> {
				if (outcome == RetryPolicy.Outcome.DROP) {
					LOG.warn("[XadiaSend] Backend rejected {} permanently (HTTP {}): {}", what, response.status(), response.body());
				} else if (debug) {
					LOG.info("[XadiaSend] Sent {} (HTTP {})", what, response.status());
				}
				removeSent(item, hb);
				synchronized (lock) {
					if (consecutiveFailures > 0) {
						LOG.info("[XadiaSend] Backend reachable again");
					}
					consecutiveFailures = 0;
					nextAttempt = Instant.EPOCH;
					authProblemLogged = false;
					offlineLogged = false;
				}
				return StepResult.SENT;
			}
			case CONFIG_PROBLEM -> {
				return failed(what, "HTTP " + response.status() + " " + response.body(), true);
			}
			default -> {
				return failed(what, "HTTP " + response.status(), false);
			}
		}
	}

	private void removeSent(QueueItem item, PendingHeartbeat hb) {
		if (item != null) {
			queue.remove(item);
			return;
		}
		synchronized (lock) {
			if (heartbeat == hb) {
				heartbeat = null;
			}
		}
	}

	private StepResult failed(String what, String reason, boolean authProblem) {
		synchronized (lock) {
			consecutiveFailures++;
			Duration delay = authProblem ? RetryPolicy.MAX_DELAY : RetryPolicy.delayAfter(consecutiveFailures);
			nextAttempt = clock.instant().plus(delay);
			if (authProblem) {
				if (!authProblemLogged) {
					LOG.warn("[XadiaSend] Backend refused {} ({}). Check \"apiToken\" and \"backendUrl\" (use https://) "
							+ "in config/xadiasend.json; data is kept, retrying every {} s.", what, reason, delay.toSeconds());
					authProblemLogged = true;
				}
			} else if (!offlineLogged || debug) {
				LOG.warn("[XadiaSend] Could not send {} ({}); retrying in {} s. Data is kept locally.",
						what, reason, delay.toSeconds());
				offlineLogged = true;
			}
		}
		return StepResult.FAILED;
	}

	int consecutiveFailures() {
		synchronized (lock) {
			return consecutiveFailures;
		}
	}

	Instant nextAttempt() {
		synchronized (lock) {
			return nextAttempt;
		}
	}
}
