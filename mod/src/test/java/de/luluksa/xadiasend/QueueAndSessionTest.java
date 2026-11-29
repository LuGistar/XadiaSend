package de.luluksa.xadiasend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.luluksa.xadiasend.config.ServerAddress;
import de.luluksa.xadiasend.kill.KillEvent;
import de.luluksa.xadiasend.net.ApiPayloads;
import de.luluksa.xadiasend.net.BackendTransport;
import de.luluksa.xadiasend.net.OutboundQueue;
import de.luluksa.xadiasend.net.QueueItem;
import de.luluksa.xadiasend.net.RetryPolicy;
import de.luluksa.xadiasend.net.SyncWorker;
import de.luluksa.xadiasend.session.Outbox;
import de.luluksa.xadiasend.session.SessionManager;
import de.luluksa.xadiasend.stats.StatsSnapshot;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QueueAndSessionTest {
	private static final UUID PLAYER = UUID.fromString("550e8400-e29b-41d4-a716-446655440000");
	private static final Instant T0 = Instant.parse("2026-11-25T17:00:00Z");
	private static final ServerAddress SERVER = new ServerAddress("play.example.com", 25565);

	private static QueueItem item(QueueItem.Kind kind, String player) {
		return new QueueItem(UUID.randomUUID().toString(), kind, "/api/v1/test", player, T0.toString(), "{}");
	}

	/** Mutable clock for deterministic retry tests. */
	static final class TestClock extends Clock {
		Instant now = T0;

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now;
		}
	}

	/** Scripted transport: each call consumes the next scripted status (or throws for -1). */
	static final class ScriptedTransport implements BackendTransport {
		final Deque<Integer> statuses = new ArrayDeque<>();
		final List<String> sentPaths = new ArrayList<>();
		final List<String> sentBodies = new ArrayList<>();

		@Override
		public Response post(String path, String jsonBody) throws IOException {
			sentPaths.add(path);
			sentBodies.add(jsonBody);
			int status = statuses.isEmpty() ? 200 : statuses.poll();
			if (status < 0) {
				throw new IOException("connection refused");
			}
			String body = status >= 400 && status < 500 && status != 404
					? "{\"error\":{\"code\":\"" + (status == 403 ? "invalid_token" : "validation_error")
							+ "\",\"message\":\"x\",\"details\":null}}"
					: "";
			return new Response(status, body);
		}
	}

	// ------------------------------------------------------------------ queue

	@Test
	void queuePersistsAndRestoresAfterRestart(@TempDir Path dir) {
		Path file = dir.resolve("xadiasend").resolve("pending-queue.json");
		OutboundQueue queue = new OutboundQueue(file, 100);
		QueueItem kill = item(QueueItem.Kind.KILL, PLAYER.toString());
		QueueItem end = item(QueueItem.Kind.SESSION_END, PLAYER.toString());
		queue.add(kill);
		queue.add(end);
		queue.persistIfDirty();
		assertTrue(Files.exists(file));

		OutboundQueue restored = new OutboundQueue(file, 100);
		assertEquals(2, restored.load());
		assertEquals(kill.id(), restored.peek().orElseThrow().id());
		assertEquals(QueueItem.Kind.KILL, restored.peek().orElseThrow().kind());
		assertEquals(end.body(), restored.snapshot().get(1).body());
	}

	@Test
	void legacyPlacementItemsAreDroppedOnLoad(@TempDir Path dir) throws IOException {
		Path file = dir.resolve("pending-queue.json");
		Files.writeString(file, """
				[{"id":"a","kind":"PLACEMENTS","path":"/api/v1/events/placements","playerUuid":"p","createdAt":"t","body":"{}"},
				 {"id":"b","kind":"KILL","path":"/api/v1/events/kills","playerUuid":"p","createdAt":"t","body":"{}"}]
				""");
		OutboundQueue queue = new OutboundQueue(file, 100);
		assertEquals(1, queue.load(), "old placement batches are dropped, the rest is kept");
		assertEquals("b", queue.peek().orElseThrow().id());
		assertTrue(Files.exists(file), "file is not treated as corrupt");
	}

	@Test
	void corruptQueueFileIsMovedAside(@TempDir Path dir) throws IOException {
		Path file = dir.resolve("pending-queue.json");
		Files.writeString(file, "[{broken");
		OutboundQueue queue = new OutboundQueue(file, 100);
		assertEquals(0, queue.load());
		assertTrue(Files.exists(dir.resolve("pending-queue.json.corrupt")));
	}

	@Test
	void onlyNewestSnapshotIsKeptButKillsAreNot(@TempDir Path dir) {
		OutboundQueue queue = new OutboundQueue(dir.resolve("q.json"), 100);
		queue.add(item(QueueItem.Kind.STATISTICS, PLAYER.toString()));
		queue.add(item(QueueItem.Kind.KILL, PLAYER.toString()));
		queue.add(item(QueueItem.Kind.KILL, PLAYER.toString()));
		QueueItem newest = item(QueueItem.Kind.STATISTICS, PLAYER.toString());
		queue.add(newest);
		List<QueueItem> items = queue.snapshot();
		assertEquals(3, items.size());
		assertEquals(2, items.stream().filter(i -> i.kind() == QueueItem.Kind.KILL).count());
		assertEquals(newest.id(), items.get(2).id());
	}

	@Test
	void boundedQueueDropsOldestNonKillFirst(@TempDir Path dir) {
		OutboundQueue queue = new OutboundQueue(dir.resolve("q.json"), 3);
		QueueItem kill = item(QueueItem.Kind.KILL, PLAYER.toString());
		queue.add(kill);
		queue.add(item(QueueItem.Kind.SESSION_START, PLAYER.toString()));
		queue.add(item(QueueItem.Kind.SESSION_END, PLAYER.toString()));
		queue.add(item(QueueItem.Kind.STATISTICS, PLAYER.toString()));
		assertEquals(3, queue.size());
		assertEquals(kill.id(), queue.peek().orElseThrow().id());
		assertFalse(queue.snapshot().stream().anyMatch(i -> i.kind() == QueueItem.Kind.SESSION_START));
	}

	// ------------------------------------------------------------------ retry / worker

	@Test
	void retryPolicyClassificationAndBackoff() {
		assertEquals(RetryPolicy.Outcome.DONE, RetryPolicy.classify(200));
		assertEquals(RetryPolicy.Outcome.DONE, RetryPolicy.classify(409));
		String backendError = "{\"error\":{\"code\":\"validation_error\",\"message\":\"m\",\"details\":null}}";
		String mismatch = "{\"error\":{\"code\":\"player_mismatch\",\"message\":\"m\",\"details\":null}}";
		assertEquals(RetryPolicy.Outcome.CONFIG_PROBLEM, RetryPolicy.classify(401));
		assertEquals(RetryPolicy.Outcome.CONFIG_PROBLEM, RetryPolicy.classify(403));
		assertEquals(RetryPolicy.Outcome.CONFIG_PROBLEM, RetryPolicy.classify(301), "redirect: wrong backendUrl");
		assertEquals(RetryPolicy.Outcome.CONFIG_PROBLEM, RetryPolicy.classify(308));
		assertEquals(RetryPolicy.Outcome.DROP, RetryPolicy.classify(403, mismatch));
		assertEquals(RetryPolicy.Outcome.DROP, RetryPolicy.classify(422, backendError));
		assertEquals(RetryPolicy.Outcome.DROP, RetryPolicy.classify(400, backendError));
		assertEquals(RetryPolicy.Outcome.RETRY, RetryPolicy.classify(422, "<html>proxy</html>"),
				"only structured backend errors may drop data");
		assertEquals(RetryPolicy.Outcome.RETRY, RetryPolicy.classify(404), "proxy without backend");
		assertEquals(RetryPolicy.Outcome.RETRY, RetryPolicy.classify(502));
		assertEquals(RetryPolicy.Outcome.RETRY, RetryPolicy.classify(429));
		assertEquals(RetryPolicy.Outcome.RETRY, RetryPolicy.classify(503));
		assertEquals(Duration.ofSeconds(5), RetryPolicy.delayAfter(1));
		assertEquals(Duration.ofSeconds(10), RetryPolicy.delayAfter(2));
		assertEquals(Duration.ofSeconds(40), RetryPolicy.delayAfter(4));
		assertEquals(Duration.ofSeconds(60), RetryPolicy.delayAfter(5));
		assertEquals(Duration.ofSeconds(60), RetryPolicy.delayAfter(50));
	}

	@Test
	void workerRetriesWithBackoffAndKeepsOrder(@TempDir Path dir) {
		TestClock clock = new TestClock();
		ScriptedTransport transport = new ScriptedTransport();
		OutboundQueue queue = new OutboundQueue(dir.resolve("q.json"), 100);
		SyncWorker worker = new SyncWorker(queue, transport, clock);
		QueueItem first = item(QueueItem.Kind.SESSION_START, PLAYER.toString());
		QueueItem second = item(QueueItem.Kind.KILL, PLAYER.toString());
		queue.add(first);
		queue.add(second);

		transport.statuses.addAll(List.of(-1, 503));
		assertEquals(SyncWorker.StepResult.FAILED, worker.step());
		assertEquals(SyncWorker.StepResult.BACKING_OFF, worker.step(), "no request during backoff");
		clock.now = clock.now.plusSeconds(5);
		assertEquals(SyncWorker.StepResult.FAILED, worker.step());
		clock.now = clock.now.plusSeconds(9);
		assertEquals(SyncWorker.StepResult.BACKING_OFF, worker.step(), "second backoff is 10 s");
		clock.now = clock.now.plusSeconds(1);
		assertEquals(SyncWorker.StepResult.SENT, worker.step());
		assertEquals(SyncWorker.StepResult.SENT, worker.step());
		assertEquals(SyncWorker.StepResult.IDLE, worker.step());
		assertEquals(4, transport.sentPaths.size(), "one request at a time, failed item retried first");
		assertEquals(0, queue.size());
	}

	@Test
	void permanentlyInvalidAndStaleItemsAreRemovedAuthErrorsAreKept(@TempDir Path dir) {
		TestClock clock = new TestClock();
		ScriptedTransport transport = new ScriptedTransport();
		OutboundQueue queue = new OutboundQueue(dir.resolve("q.json"), 100);
		SyncWorker worker = new SyncWorker(queue, transport, clock);
		queue.add(item(QueueItem.Kind.STATISTICS, PLAYER.toString()));
		transport.statuses.add(409);
		assertEquals(SyncWorker.StepResult.SENT, worker.step());
		assertEquals(0, queue.size(), "stale snapshot is final");

		queue.add(item(QueueItem.Kind.KILL, PLAYER.toString()));
		transport.statuses.add(422);
		worker.step();
		assertEquals(0, queue.size(), "invalid item does not block the queue");

		queue.add(item(QueueItem.Kind.KILL, PLAYER.toString()));
		transport.statuses.add(401);
		assertEquals(SyncWorker.StepResult.FAILED, worker.step());
		assertEquals(1, queue.size(), "data kept until the token is fixed");
		clock.now = clock.now.plusSeconds(59);
		assertEquals(SyncWorker.StepResult.BACKING_OFF, worker.step());
		clock.now = clock.now.plusSeconds(1);
		assertEquals(SyncWorker.StepResult.SENT, worker.step());
	}

	@Test
	void heartbeatIsSentFirstAndOnlyNewestIsKept(@TempDir Path dir) {
		ScriptedTransport transport = new ScriptedTransport();
		OutboundQueue queue = new OutboundQueue(dir.resolve("q.json"), 100);
		SyncWorker worker = new SyncWorker(queue, transport, new TestClock());
		queue.add(item(QueueItem.Kind.KILL, PLAYER.toString()));
		worker.offerHeartbeat("{\"n\":1}");
		worker.offerHeartbeat("{\"n\":2}");
		worker.step();
		worker.step();
		assertEquals(SyncWorker.StepResult.IDLE, worker.step());
		assertEquals(List.of(ApiPayloads.SESSION_HEARTBEAT, "/api/v1/test"), transport.sentPaths);
		assertEquals("{\"n\":2}", transport.sentBodies.getFirst());
	}

	@Test
	void heartbeatWaitsBehindQueuedSessionLifecycle(@TempDir Path dir) {
		ScriptedTransport transport = new ScriptedTransport();
		OutboundQueue queue = new OutboundQueue(dir.resolve("q.json"), 100);
		SyncWorker worker = new SyncWorker(queue, transport, new TestClock());
		queue.add(new QueueItem(UUID.randomUUID().toString(), QueueItem.Kind.SESSION_END, ApiPayloads.SESSION_END,
				PLAYER.toString(), T0.toString(), "{}"));
		queue.add(new QueueItem(UUID.randomUUID().toString(), QueueItem.Kind.SESSION_START, ApiPayloads.SESSION_START,
				PLAYER.toString(), T0.toString(), "{}"));
		worker.offerHeartbeat("{}");
		for (int i = 0; i < 3; i++) {
			worker.step();
		}
		assertEquals(List.of(ApiPayloads.SESSION_END, ApiPayloads.SESSION_START, ApiPayloads.SESSION_HEARTBEAT),
				transport.sentPaths);
	}

	@Test
	void workerThreadDrainsQueueAndStopsCleanly(@TempDir Path dir) throws InterruptedException {
		ScriptedTransport transport = new ScriptedTransport();
		Path file = dir.resolve("q.json");
		OutboundQueue queue = new OutboundQueue(file, 100);
		SyncWorker worker = new SyncWorker(queue, transport, Clock.systemUTC());
		worker.start();
		queue.add(item(QueueItem.Kind.SESSION_START, PLAYER.toString()));
		worker.wake();
		long deadline = System.currentTimeMillis() + 5000;
		while (queue.size() > 0 && System.currentTimeMillis() < deadline) {
			Thread.sleep(20);
		}
		worker.shutdown(Duration.ofSeconds(2));
		assertEquals(0, queue.size());
		assertEquals(1, transport.sentPaths.size());
	}

	// ------------------------------------------------------------------ session state machine

	static final class RecordingOutbox implements Outbox {
		final List<QueueItem> items = new ArrayList<>();
		final List<String> heartbeats = new ArrayList<>();
		int cleared;

		@Override
		public void enqueue(QueueItem item) {
			items.add(item);
		}

		@Override
		public void heartbeat(String body) {
			heartbeats.add(body);
		}

		@Override
		public void clearHeartbeat() {
			cleared++;
		}
	}

	private static StatsSnapshot snapshot(UUID session, Instant at) {
		return new StatsSnapshot(PLAYER, "LuLuksa", session, at, 100, 1, 0, 0, 0, 0, 0, Map.of("minecraft:stone", 3L), Map.of(),
				Map.of());
	}

	@Test
	void sessionLifecycleSchedulesHeartbeatsAndStatistics() {
		RecordingOutbox outbox = new RecordingOutbox();
		SessionManager sessions = new SessionManager(outbox, Duration.ofSeconds(15), Duration.ofSeconds(60));
		assertFalse(sessions.tick(T0).requestStatistics(), "idle: nothing to do");

		SessionManager.ActiveSession s = sessions.start(PLAYER, "LuLuksa", T0, SERVER);
		assertEquals(QueueItem.Kind.SESSION_START, outbox.items.getFirst().kind());
		JsonObject start = JsonParser.parseString(outbox.items.getFirst().body()).getAsJsonObject();
		assertEquals(s.sessionId().toString(), start.get("session_id").getAsString());

		assertTrue(sessions.tick(T0).requestStatistics(), "full statistics requested immediately");
		assertFalse(sessions.tick(T0.plusSeconds(14)).requestStatistics());
		assertEquals(0, outbox.heartbeats.size());
		sessions.tick(T0.plusSeconds(15));
		assertEquals(1, outbox.heartbeats.size());
		sessions.tick(T0.plusSeconds(30));
		assertEquals(2, outbox.heartbeats.size());
		assertTrue(sessions.tick(T0.plusSeconds(60)).requestStatistics());

		assertTrue(sessions.submitSnapshot(snapshot(s.sessionId(), T0.plusSeconds(61))));
		assertFalse(sessions.submitSnapshot(snapshot(s.sessionId(), T0.plusSeconds(61))), "no duplicate snapshot");
		assertFalse(sessions.submitSnapshot(snapshot(UUID.randomUUID(), T0.plusSeconds(62))), "other session");

		sessions.end(T0.plusSeconds(90), Optional.of(snapshot(s.sessionId(), T0.plusSeconds(89))));
		List<QueueItem.Kind> kinds = outbox.items.stream().map(QueueItem::kind).toList();
		assertEquals(List.of(QueueItem.Kind.SESSION_START, QueueItem.Kind.STATISTICS, QueueItem.Kind.STATISTICS,
				QueueItem.Kind.SESSION_END), kinds);
		assertEquals(1, outbox.cleared);
		assertFalse(sessions.isActive());
		for (QueueItem item : outbox.items) {
			assertEquals(SERVER.toString(),
					JsonParser.parseString(item.body()).getAsJsonObject().get("server_address").getAsString());
		}
		assertEquals(SERVER.toString(), JsonParser.parseString(outbox.heartbeats.getFirst())
				.getAsJsonObject().get("server_address").getAsString());

		// After the session: no heartbeats, no data accepted for the old session.
		int heartbeats = outbox.heartbeats.size();
		sessions.tick(T0.plusSeconds(200));
		assertEquals(heartbeats, outbox.heartbeats.size());
		assertFalse(sessions.submitKill(new KillEvent(UUID.randomUUID(), s.sessionId(), UUID.randomUUID(), "P",
				T0.plusSeconds(201), "death.attack.player")));
	}

	@Test
	void reconnectCreatesNewSessionAndEndsPreviousOne() {
		RecordingOutbox outbox = new RecordingOutbox();
		SessionManager sessions = new SessionManager(outbox, Duration.ofSeconds(15), Duration.ofSeconds(60));
		ServerAddress nextServer = new ServerAddress("other.example.com", 25566);
		SessionManager.ActiveSession first = sessions.start(PLAYER, "LuLuksa", T0, SERVER);
		SessionManager.ActiveSession second = sessions.start(PLAYER, "LuLuksa", T0.plusSeconds(5), nextServer);
		assertFalse(first.sessionId().equals(second.sessionId()));
		List<QueueItem.Kind> kinds = outbox.items.stream().map(QueueItem::kind).toList();
		assertEquals(List.of(QueueItem.Kind.SESSION_START, QueueItem.Kind.SESSION_END, QueueItem.Kind.SESSION_START),
				kinds);
		JsonObject end = JsonParser.parseString(outbox.items.get(1).body()).getAsJsonObject();
		assertEquals(first.sessionId().toString(), end.get("session_id").getAsString());
		assertEquals(SERVER.toString(), end.get("server_address").getAsString());
		JsonObject start = JsonParser.parseString(outbox.items.get(2).body()).getAsJsonObject();
		assertEquals(nextServer.toString(), start.get("server_address").getAsString());
		assertTrue(sessions.submitKill(new KillEvent(UUID.randomUUID(), second.sessionId(), UUID.randomUUID(), "P",
				T0.plusSeconds(6), "death.attack.player")));
		JsonObject kill = JsonParser.parseString(outbox.items.getLast().body()).getAsJsonObject();
		assertEquals(nextServer.toString(), kill.get("server_address").getAsString());
	}
}
