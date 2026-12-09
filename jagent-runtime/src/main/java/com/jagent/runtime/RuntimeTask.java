package com.jagent.runtime;

/**
 * Task snapshot: the runtime view of one submission (status + failure reason + deliverable).
 *
 * @param taskId      task id generated at submission, the tracking key for the whole run
 * @param goal        goal snapshot taken at submission
 * @param status      current status
 * @param failure     failure reason (null unless {@link RuntimeTaskStatus#FAILED})
 * @param deliverable deliverable summary filled by the runtime on completion
 * @param createdAt   submission time (epoch millis)
 * @param updatedAt   time of the latest status change (epoch millis)
 */
public record RuntimeTask(
        String taskId,
        GoalSpec goal,
        RuntimeTaskStatus status,
        String failure,
        String deliverable,
        long createdAt,
        long updatedAt) {
}
