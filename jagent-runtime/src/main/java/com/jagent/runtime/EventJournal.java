package com.jagent.runtime;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * In-memory event journal: appends runtime events with a globally increasing
 * sequence number and serves full/incremental pulls per task.
 *
 * <p>Sequence numbers increase across tasks so a single cursor can consume the
 * whole stream (e.g. for CLI rendering of concurrent tasks).
 */
public final class EventJournal {

    private final AtomicLong sequence = new AtomicLong();

    private final Map<String, List<RuntimeEvent>> eventsByTask = new ConcurrentHashMap<>();

    /**
     * Append an event.
     *
     * @param taskId  task id
     * @param kind    event type
     * @param summary human-readable summary
     * @return the appended event
     */
    public RuntimeEvent append(final String taskId, final RuntimeEvent.Kind kind, final String summary) {
        final RuntimeEvent event = new RuntimeEvent(
                taskId, sequence.incrementAndGet(), kind, summary, Instant.now());
        eventsByTask.computeIfAbsent(taskId, k -> new CopyOnWriteArrayList<>()).add(event);
        return event;
    }

    /**
     * Full event list of a task.
     *
     * @param taskId task id
     * @return events in ascending sequence order
     */
    public List<RuntimeEvent> events(final String taskId) {
        return events(taskId, 0);
    }

    /**
     * Incremental event pull.
     *
     * @param taskId        task id
     * @param afterSequence only return events with a sequence greater than this value
     * @return events in ascending sequence order
     */
    public List<RuntimeEvent> events(final String taskId, final long afterSequence) {
        final List<RuntimeEvent> taskEvents = eventsByTask.getOrDefault(taskId, List.of());
        return taskEvents.stream().filter(e -> e.sequence() > afterSequence).toList();
    }
}
