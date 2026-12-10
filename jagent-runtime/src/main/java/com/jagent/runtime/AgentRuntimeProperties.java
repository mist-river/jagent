package com.jagent.runtime;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Runtime tuning knobs, bound under the {@code jagent.agent} prefix.
 *
 * <p>Defaults carry over battle-tested behavior for rate-limited model gateways:
 * serial execution, retries with exponential backoff long enough to cross a short
 * rate-limit window (15s/30s/60s), and an iteration bound against runaway tool loops.
 *
 * @param maxIterations     tool-call round upper bound per task (runaway-loop guard)
 * @param retries           LLM call retries after failure before the task is marked ERROR
 * @param backoffInitialMs  first retry backoff in milliseconds
 * @param backoffMultiplier backoff growth per retry
 * @param backoffMaxMs      backoff ceiling in milliseconds
 * @param taskTimeoutSeconds total task time budget in seconds (0 = no limit)
 * @param workspaceDir      task workspace root directory (relative to the working
 *                          directory, or absolute)
 * @param maxContextTokens  context budget in estimated tokens (chars/4); when the
 *                          message history exceeds it, the prefix is summarized
 *                          (0 = compression disabled)
 * @param compressionKeepLast message count kept verbatim after compression (the
 *                          recent tail window)
 */
@ConfigurationProperties(prefix = "jagent.agent")
public record AgentRuntimeProperties(
        int maxIterations,
        int retries,
        long backoffInitialMs,
        double backoffMultiplier,
        long backoffMaxMs,
        long taskTimeoutSeconds,
        String workspaceDir,
        int maxContextTokens,
        int compressionKeepLast) {

    public AgentRuntimeProperties {
        if (maxIterations <= 0) {
            maxIterations = 200;
        }
        if (retries < 0) {
            retries = 3;
        }
        if (backoffInitialMs < 0) {
            backoffInitialMs = 15_000L;
        }
        if (backoffMultiplier < 1) {
            backoffMultiplier = 2.0d;
        }
        if (backoffMaxMs < 0) {
            backoffMaxMs = 60_000L;
        }
        if (taskTimeoutSeconds < 0) {
            taskTimeoutSeconds = 3_600L;
        }
        if (workspaceDir == null || workspaceDir.isBlank()) {
            workspaceDir = "data/agent-workspaces";
        }
        if (maxContextTokens < 0) {
            maxContextTokens = 0;
        }
        if (compressionKeepLast < 0) {
            compressionKeepLast = 4;
        }
    }

    /** Property defaults (kept in sync with the compact constructor). */
    public static AgentRuntimeProperties defaults() {
        return new AgentRuntimeProperties(200, 3, 15_000L, 2.0d, 60_000L, 3_600L,
                "data/agent-workspaces", 0, 4);
    }
}
