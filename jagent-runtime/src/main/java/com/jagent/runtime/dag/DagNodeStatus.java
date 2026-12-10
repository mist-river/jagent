package com.jagent.runtime.dag;

/**
 * Outcome of one plan node.
 */
public enum DagNodeStatus {
    /** Node completed with a deliverable. */
    DONE,

    /** Node failed; downstream dependents are skipped. */
    ERROR,

    /** Node skipped because an upstream node failed. */
    SKIPPED
}
