package com.jagent.runtime;

/**
 * Task status snapshot exposed by {@link AgentRuntime}.
 *
 * <p>Runtimes map their internal state machines onto this enum; consumers (CLI,
 * pipelines) observe only this view.
 */
public enum RuntimeTaskStatus {

    /** Planning: the goal is being broken down before execution. */
    PLANNING,

    /** Waiting for a human decision (plan or step confirmation). */
    WAITING_CONFIRM,

    /** Running: the tool-call loop is executing. */
    RUNNING,

    /** Reviewing: checking the result against the goal. */
    REVIEWING,

    /** Paused: resumable. */
    PAUSED,

    /** Completed: the deliverable was produced. */
    COMPLETED,

    /** Failed: resumable. */
    FAILED,

    /** Cancelled: final, not resumable. */
    CANCELLED;

    /**
     * Whether this status is final (no further transitions).
     *
     * @return true if the task has ended
     */
    public boolean isFinal() {
        return this == COMPLETED || this == FAILED || this == CANCELLED;
    }
}
