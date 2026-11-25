package de.luluksa.xadiasend.session;

import de.luluksa.xadiasend.net.QueueItem;

/** Destination for outgoing data; implemented by the persistent queue plus sync worker. */
public interface Outbox {
	void enqueue(QueueItem item);

	void heartbeat(String body);

	void clearHeartbeat();
}
