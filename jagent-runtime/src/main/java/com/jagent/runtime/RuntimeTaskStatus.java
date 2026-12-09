package com.jagent.runtime;

/**
 * Task status snapshot exposed by {@link AgentRuntime}.
 *
 * <p>Runtimes map their internal state machines onto this enum; consumers (CLI,
 * pipelines) observe only this view.
 *
 * <p>Lifecycle: {@code PLANNING -> EXECUTING -> DONE}, with {@code ERROR} as a
 * resumable terminal branch; {@code SUSPENDED} pauses the loop and {@code ABORTED}
 * is the non-resumable terminal reached by cancellation.
 */
public enum RuntimeTaskStatus {

    /** Planning: the task is being set up before the tool-call loop starts. */
    PLANNING,

    /** Awaiting a human decision before continuing. */
    AWAITING_APPROVAL,

    /** Executing: the tool-call loop is running. */
    EXECUTING,

    /** Verifying: checking the result against the goal. */
    VERIFYING,

    /** Suspended: paused, resumable. */
    SUSPENDED,

    /** Done: the deliverable was produced. */
    DONE,

    /** Error: the task failed; resumable. */
    ERROR,

    /** Aborted: cancelled, final, not resumable. */
    ABORTED;

    /**
     * Whether this status is final (no further transitions).
     *
     * @return true if the task has ended
     */
    public boolean isFinal() {
        return this == DONE || this == ERROR || this == ABORTED;
    }
}
