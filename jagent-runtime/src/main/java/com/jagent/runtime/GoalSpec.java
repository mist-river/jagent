package com.jagent.runtime;

import java.util.Map;

/**
 * Task goal and context: the objective of a single agent run.
 *
 * <p>Context trimming convention: {@code context} should carry only a summary of the
 * subject scope (e.g. anchor/pointer lists), never full source text. Full content is
 * retrieved on demand through the task tools, keeping prompts bounded for large inputs.
 *
 * @param goal    natural-language objective (what to produce, quality requirements)
 * @param context subject scope summary attached to the goal
 * @param options runtime options (e.g. {@code model=<name>}; keys are implementation-specific)
 */
public record GoalSpec(String goal, String context, Map<String, String> options) {
}
