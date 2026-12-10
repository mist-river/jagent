package com.jagent.runtime.dag;

import com.jagent.runtime.AgentRuntime;
import com.jagent.runtime.GoalSpec;
import com.jagent.runtime.RuntimeTask;
import com.jagent.runtime.RuntimeTaskStatus;
import com.jagent.runtime.tool.RuntimeTool;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Executes a {@link DagPlan} on an {@link AgentRuntime}.
 *
 * <p>Scheduling model:
 * <ol>
 *   <li>topological sort (Kahn's algorithm) rejects cycles up front;</li>
 *   <li>each node runs as one agent task (same tool surface); the deliverables of
 *       its upstream nodes are injected as context, so nodes share results without
 *       a shared conversation;</li>
 *   <li>nodes whose dependencies are all complete run in parallel on a virtual
 *       thread scheduler (bounded only by the plan's width);</li>
 *   <li>a failed node marks its transitive dependents {@code SKIPPED}.</li>
 * </ol>
 *
 * <p>The executor only orchestrates: retries, backoff, timeouts and event journaling
 * stay inside the runtime per task.
 */
public final class DagExecutor {

    private final AgentRuntime runtime;

    private final ExecutorService scheduler;

    public DagExecutor(final AgentRuntime runtime) {
        this(runtime, Executors.newVirtualThreadPerTaskExecutor());
    }

    public DagExecutor(final AgentRuntime runtime, final ExecutorService scheduler) {
        this.runtime = runtime;
        this.scheduler = scheduler;
    }

    /**
     * Execute the plan and wait for every node to reach a final outcome.
     *
     * @param plan  plan to execute
     * @param tools tool surface shared by all node tasks
     * @return results by node id
     * @throws IllegalArgumentException the plan contains a cycle
     */
    public Map<String, DagResult> execute(final DagPlan plan, final List<RuntimeTool> tools) {
        // Shared across node threads: merge must be atomic so exactly one
        // finisher of a node's last dependency schedules it (HashMap lost updates).
        final Map<String, Integer> remainingDeps = new ConcurrentHashMap<>();
        final Map<String, List<String>> successors = new HashMap<>();
        for (final DagPlan.Node node : plan.nodes().values()) {
            remainingDeps.putIfAbsent(node.id(), 0);
            successors.putIfAbsent(node.id(), new ArrayList<>());
            for (final String dep : node.dependsOn()) {
                remainingDeps.merge(node.id(), 1, Integer::sum);
                successors.computeIfAbsent(dep, key -> new ArrayList<>()).add(node.id());
            }
        }

        // Kahn topological sort on a copy; processed < total means a cycle exists
        final Map<String, Integer> sortDeps = new HashMap<>(remainingDeps);
        final Deque<String> ready = new ArrayDeque<>();
        sortDeps.forEach((id, count) -> {
            if (count == 0) {
                ready.add(id);
            }
        });
        int processed = 0;
        while (!ready.isEmpty()) {
            final String id = ready.poll();
            processed++;
            for (final String successor : successors.getOrDefault(id, List.of())) {
                if (sortDeps.merge(successor, -1, Integer::sum) == 0) {
                    ready.add(successor);
                }
            }
        }
        if (processed != plan.nodes().size()) {
            throw new IllegalArgumentException("DAG 存在环，无法执行");
        }

        final Map<String, DagResult> results = new ConcurrentHashMap<>();
        final Map<String, String> deliverables = new ConcurrentHashMap<>();
        final CountDownLatch allDone = new CountDownLatch(plan.nodes().size());
        for (final Map.Entry<String, Integer> entry : remainingDeps.entrySet()) {
            if (entry.getValue() == 0) {
                schedule(plan, entry.getKey(), tools, results, deliverables, successors, remainingDeps, allDone);
            }
        }
        try {
            allDone.await();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("DAG 执行被中断", e);
        }
        return results;
    }

    private void schedule(final DagPlan plan, final String nodeId, final List<RuntimeTool> tools,
            final Map<String, DagResult> results, final Map<String, String> deliverables,
            final Map<String, List<String>> successors, final Map<String, Integer> remainingDeps,
            final CountDownLatch allDone) {
        scheduler.submit(() -> {
            try {
                runNode(plan, nodeId, tools, results, deliverables);
            } catch (final Throwable t) {
                t.printStackTrace();
            } finally {
                releaseSuccessors(plan, nodeId, tools, results, deliverables, successors, remainingDeps, allDone);
                allDone.countDown();
            }
        });
    }

    /** Run one node as an agent task and record its outcome. */
    private void runNode(final DagPlan plan, final String nodeId, final List<RuntimeTool> tools,
            final Map<String, DagResult> results, final Map<String, String> deliverables) {
        final DagPlan.Node node = plan.nodes().get(nodeId);
        try {
            final StringBuilder context = new StringBuilder();
            for (final String dep : node.dependsOn()) {
                context.append("【上游节点 ").append(dep).append(" 的结果】\n")
                        .append(deliverables.getOrDefault(dep, ""))
                        .append("\n\n");
            }
            final RuntimeTask submitted = runtime.submit(
                    new GoalSpec(node.goal(), context.toString(), Map.of()), tools);
            final RuntimeTask finished = awaitFinal(submitted.taskId());
            if (finished.status() == RuntimeTaskStatus.DONE) {
                deliverables.put(nodeId, finished.deliverable() == null ? "" : finished.deliverable());
                results.put(nodeId, new DagResult(nodeId, DagNodeStatus.DONE, finished.deliverable(), null));
            } else {
                results.put(nodeId, new DagResult(nodeId, DagNodeStatus.ERROR, null, finished.failure()));
            }
        } catch (final Exception e) {
            results.put(nodeId, new DagResult(nodeId, DagNodeStatus.ERROR, null, e.getMessage()));
        }
    }

    /** Decrement dependents; run them when ready, or skip them when an upstream failed. */
    private void releaseSuccessors(final DagPlan plan, final String nodeId, final List<RuntimeTool> tools,
            final Map<String, DagResult> results, final Map<String, String> deliverables,
            final Map<String, List<String>> successors, final Map<String, Integer> remainingDeps,
            final CountDownLatch allDone) {
        for (final String successor : successors.getOrDefault(nodeId, List.of())) {
            if (remainingDeps.merge(successor, -1, Integer::sum) != 0) {
                continue;
            }
            final String failedUpstream = plan.nodes().get(successor).dependsOn().stream()
                    .map(results::get)
                    .filter(result -> result == null || !result.ok())
                    .map(DagResult::nodeId)
                    .findFirst()
                    .orElse(null);
            if (failedUpstream != null) {
                results.put(successor, new DagResult(successor, DagNodeStatus.SKIPPED, null,
                        "上游节点失败: " + failedUpstream));
                allDone.countDown();
                releaseSuccessors(plan, successor, tools, results, deliverables, successors, remainingDeps, allDone);
            } else {
                schedule(plan, successor, tools, results, deliverables, successors, remainingDeps, allDone);
            }
        }
    }

    private RuntimeTask awaitFinal(final String taskId) throws InterruptedException {
        while (true) {
            final RuntimeTask task = runtime.status(taskId);
            if (task != null && task.status().isFinal()) {
                return task;
            }
            Thread.sleep(20);
        }
    }
}
