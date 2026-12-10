package com.jagent.runtime.dag;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * A DAG-shaped plan: nodes with goal prompts and dependency edges.
 *
 * <p>A node runs as one agent task; its prompt is augmented with the deliverables of
 * its upstream nodes as context, so downstream steps see upstream results without a
 * shared conversation. Cycles are rejected by {@link DagExecutor} at execution time.
 *
 * @param nodes nodes by id (insertion order)
 */
public record DagPlan(Map<String, Node> nodes) {

    /** One plan node: a goal prompt plus its upstream node ids. */
    public record Node(String id, String goal, Set<String> dependsOn) {

        public Node {
            dependsOn = Set.copyOf(dependsOn);
        }
    }

    /** Fluent builder (node ids must be unique). */
    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {

        private final Map<String, Node> nodes = new LinkedHashMap<>();

        /**
         * Add a node.
         *
         * @param id        unique node id
         * @param goal      task prompt for this node
         * @param dependsOn upstream node ids (must exist in the plan)
         * @return this builder
         */
        public Builder node(final String id, final String goal, final String... dependsOn) {
            if (nodes.containsKey(id)) {
                throw new IllegalArgumentException("duplicate node id: " + id);
            }
            nodes.put(id, new Node(id, goal, Set.of(dependsOn)));
            return this;
        }

        public DagPlan build() {
            final DagPlan plan = new DagPlan(Map.copyOf(nodes));
            for (final Node node : plan.nodes().values()) {
                for (final String dep : node.dependsOn()) {
                    if (!plan.nodes().containsKey(dep)) {
                        throw new IllegalArgumentException(
                                "node " + node.id() + " depends on unknown node: " + dep);
                    }
                }
            }
            return plan;
        }
    }
}
