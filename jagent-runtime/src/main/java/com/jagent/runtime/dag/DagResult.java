package com.jagent.runtime.dag;

/**
 * Execution result of one plan node.
 *
 * @param nodeId      node id
 * @param status      DONE / ERROR / SKIPPED
 * @param deliverable node deliverable (DONE only)
 * @param failure     failure reason (ERROR / SKIPPED)
 */
public record DagResult(String nodeId, DagNodeStatus status, String deliverable, String failure) {

    public boolean ok() {
        return status == DagNodeStatus.DONE;
    }
}
