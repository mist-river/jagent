package com.jagent.runtime;

import com.jagent.runtime.tool.RuntimeTool;
import org.springframework.ai.tool.ToolCallback;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Agent runtime SPI (thin contract): the "goal to task execution" abstraction.
 *
 * <p>Pipelines depend only on this interface and are unaware of the runtime
 * implementation. The default implementation is {@link SimpleAgentRuntime}, a
 * self-contained tool-call loop on top of a Spring AI {@code ChatModel}.
 *
 * <p>Contract semantics:
 * <ul>
 *   <li>{@link #submit(GoalSpec, List)} returns a task snapshot immediately
 *       (execution is driven asynchronously and does not block the caller);</li>
 *   <li>{@link #events(String)} / {@link #events(String, long)} pull the event
 *       stream incrementally by sequence number;</li>
 *   <li>{@link #control(String, RuntimeControl)} applies pause / resume / cancel
 *       to non-final tasks;</li>
 *   <li>{@link #status(String)} returns the latest snapshot.</li>
 * </ul>
 */
public interface AgentRuntime {

    /**
     * Runtime type identifier (key for registry-based lookup).
     *
     * @return type name, e.g. {@code simple}
     */
    String type();

    /**
     * Submit a goal and return the task snapshot (initial status; execution is asynchronous).
     *
     * @param goal  task goal + subject scope summary (context trimming: full content
     *              is fetched through the tools on demand)
     * @param tools tool implementations available to this task (the adapter maps
     *              them onto the concrete runtime's tool form)
     * @return task snapshot (contains the taskId used for status/events tracking)
     */
    RuntimeTask submit(GoalSpec goal, List<RuntimeTool> tools);

    /**
     * Submit a goal with additional model-facing tool callbacks alongside the
     * {@link RuntimeTool} surface, e.g. tools discovered over MCP and provided by
     * the framework as {@link ToolCallback}s.
     *
     * <p>The runtime tool-call loop treats both sources uniformly: local
     * {@link RuntimeTool} methods and external callbacks join the same round trip
     * and feedback cycle.
     *
     * @param goal               task goal + subject scope summary
     * @param tools              runtime tool implementations (may be empty)
     * @param externalCallbacks  framework-provided tool callbacks (may be empty)
     * @return task snapshot (contains the taskId used for status/events tracking)
     * @throws UnsupportedOperationException the implementation cannot execute
     *                                       external callbacks (fallback path)
     */
    default RuntimeTask submit(final GoalSpec goal, final List<RuntimeTool> tools,
            final List<ToolCallback> externalCallbacks) {
        if (externalCallbacks == null || externalCallbacks.isEmpty()) {
            return submit(goal, tools);
        }
        throw new UnsupportedOperationException(
                "external tool callbacks not supported by runtime type " + type());
    }

    /**
     * Pull all events of a task.
     *
     * @param taskId task id
     * @return events in ascending sequence order
     */
    List<RuntimeEvent> events(String taskId);

    /**
     * Pull events incrementally.
     *
     * @param taskId        task id
     * @param afterSequence only return events with a sequence number greater than
     *                      this value (0 for the full stream)
     * @return events in ascending sequence order
     */
    List<RuntimeEvent> events(String taskId, long afterSequence);

    /**
     * Control a task (pause / resume / cancel).
     *
     * @param taskId  task id
     * @param control control action
     * @return task snapshot after the control
     * @throws IllegalArgumentException task does not exist or the current status
     *                                  does not support the control
     */
    RuntimeTask control(String taskId, RuntimeControl control);

    /**
     * Query the latest task status.
     *
     * @param taskId task id
     * @return task snapshot; {@code null} if the task does not exist
     */
    RuntimeTask status(String taskId);

    /**
     * Task workspace root directory (optional capability): the directory where the
     * runtime lets the agent persist task products (drafts, checkpoints).
     *
     * <p>Use case: when a task completes but the pipeline's own artifact tool was not
     * called, the pipeline can recover products from this directory instead of failing.
     * Implementations that cannot provide a workspace return {@link Optional#empty()}
     * (the default).
     *
     * @param taskId task id
     * @return workspace root directory; empty when unavailable
     */
    default Optional<Path> workspaceDir(final String taskId) {
        return Optional.empty();
    }
}
