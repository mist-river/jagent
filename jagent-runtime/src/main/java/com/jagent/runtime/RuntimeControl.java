package com.jagent.runtime;

/**
 * Task control action, applied to non-final tasks.
 */
public enum RuntimeControl {

    /** Pause: stop after the current tool-call round; resumable. */
    PAUSE,

    /** Resume: continue from pause, or re-run from a failed state. */
    RESUME,

    /** Cancel: interrupt execution and reach a final state; not resumable. */
    CANCEL
}
