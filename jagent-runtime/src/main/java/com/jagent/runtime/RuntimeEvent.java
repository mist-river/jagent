package com.jagent.runtime;

import java.time.Instant;

/**
 * Runtime event: the observable stream of a task execution.
 *
 * <p>Sequence numbers increase globally, enabling incremental pulls through
 * {@link AgentRuntime#events(String, long)}.
 *
 * @param taskId    task id
 * @param sequence  event sequence number (starting at 1, globally increasing)
 * @param kind      event type
 * @param summary   human-readable summary (step title / tool name / artifact note)
 * @param timestamp occurrence time
 */
public record RuntimeEvent(
        String taskId,
        long sequence,
        Kind kind,
        String summary,
        Instant timestamp) {

    /** Event type. */
    public enum Kind {
        /** Step state change (start / completion / retry). */
        STEP,

        /** Tool invocation (tool name + argument summary). */
        TOOL_CALL,

        /** Artifact written to disk. */
        ARTIFACT,

        /** Human decision point. */
        DECISION
    }
}
