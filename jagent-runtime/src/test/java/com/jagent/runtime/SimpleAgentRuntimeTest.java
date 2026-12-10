package com.jagent.runtime;

import com.jagent.runtime.tool.RuntimeTool;
import com.jagent.runtime.tool.ToolSpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.method.MethodToolCallback;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class SimpleAgentRuntimeTest {

    /** Shared by all tests; drained in {@link #shutdownExecutor()} so task threads
     *  finish their workspace writes before JUnit deletes the temp dir. */
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    @AfterEach
    void shutdownExecutor() throws InterruptedException {
        executor.shutdown();
        if (!executor.awaitTermination(15, TimeUnit.SECONDS)) {
            executor.shutdownNow();
        }
    }

    public interface EchoTool extends RuntimeTool {

        @ToolSpec(description = "Echo the input", inputSchema = """
                {"type":"object","properties":{"text":{"type":"string"}},"required":["text"]}
                """)
        String echo(String text);
    }

    private AgentRuntimeProperties fastProperties(final Path dir) {
        return new AgentRuntimeProperties(100, 3, 5L, 2.0d, 20L, 60L, dir.toString(), 0, 4);
    }

    /** Scripted model: first round requests a tool call, feedback round returns plain text. */
    private ChatModel scriptedModel(final AtomicInteger toolCalls) {
        return prompt -> {
            final boolean feedback = prompt.getInstructions().stream()
                    .anyMatch(m -> m.getMessageType() == MessageType.TOOL);
            if (feedback) {
                toolCalls.incrementAndGet();
                return new ChatResponse(List.of(new Generation(new AssistantMessage("done"))));
            }
            return new ChatResponse(List.of(new Generation(AssistantMessage.builder()
                    .toolCalls(List.of(new AssistantMessage.ToolCall("c1", "function", "echo",
                            "{\"text\":\"hi\"}")))
                    .build())));
        };
    }

    private RuntimeTask awaitFinal(final AgentRuntime runtime, final String taskId, final long timeoutMs)
            throws InterruptedException {
        final long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            final RuntimeTask task = runtime.status(taskId);
            if (task.status().isFinal()) {
                return task;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("task did not reach a final state: " + runtime.status(taskId));
    }

    @Test
    void executesToolLoopToCompletion(@TempDir final Path dir) throws InterruptedException {
        final AtomicInteger calls = new AtomicInteger();
        final SimpleAgentRuntime runtime = new SimpleAgentRuntime(scriptedModel(calls),
                fastProperties(dir), new TaskWorkspace(dir), null, executor);
        final RuntimeTask submitted = runtime.submit(
                new GoalSpec("say hello", "", Map.of()),
                List.of(new EchoTool() {
                    @Override
                    public String echo(final String text) {
                        return "echo:" + text;
                    }
                }));
        assertThat(submitted.status()).isEqualTo(RuntimeTaskStatus.PLANNING);
        final RuntimeTask finished = awaitFinal(runtime, submitted.taskId(), 5_000);
        assertThat(finished.status()).isEqualTo(RuntimeTaskStatus.DONE);
        assertThat(finished.deliverable()).isEqualTo("done");
        assertThat(calls.get()).isEqualTo(1);
        // events: submit STEP, run STEP, TOOL_CALL, completion STEP
        final List<RuntimeEvent> events = runtime.events(submitted.taskId());
        assertThat(events).extracting(RuntimeEvent::kind)
                .contains(RuntimeEvent.Kind.TOOL_CALL, RuntimeEvent.Kind.STEP);
        assertThat(events).extracting(RuntimeEvent::sequence).isSorted();
        // workspace exposed
        assertThat(runtime.workspaceDir(submitted.taskId())).contains(dir.resolve(submitted.taskId()));
        assertThat(dir.resolve(submitted.taskId()).resolve("checkpoint.json")).exists();
    }

    @Test
    void retriesWithBackoffThenSucceeds(@TempDir final Path dir) throws InterruptedException {
        final AtomicInteger attempts = new AtomicInteger();
        final ChatModel flaky = prompt -> {
            if (attempts.incrementAndGet() <= 2) {
                throw new IllegalStateException("transient failure");
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("recovered"))));
        };
        final SimpleAgentRuntime runtime = new SimpleAgentRuntime(flaky,
                fastProperties(dir), new TaskWorkspace(dir), null, executor);
        final RuntimeTask submitted = runtime.submit(new GoalSpec("g", "", Map.of()), List.of());
        final RuntimeTask finished = awaitFinal(runtime, submitted.taskId(), 5_000);
        assertThat(finished.status()).isEqualTo(RuntimeTaskStatus.DONE);
        assertThat(attempts.get()).isEqualTo(3);
    }

    @Test
    void failsAfterRetriesExhausted(@TempDir final Path dir) throws InterruptedException {
        final ChatModel alwaysFails = prompt -> {
            throw new IllegalStateException("boom");
        };
        final SimpleAgentRuntime runtime = new SimpleAgentRuntime(alwaysFails,
                fastProperties(dir), new TaskWorkspace(dir), null, executor);
        final RuntimeTask submitted = runtime.submit(new GoalSpec("g", "", Map.of()), List.of());
        final RuntimeTask finished = awaitFinal(runtime, submitted.taskId(), 5_000);
        assertThat(finished.status()).isEqualTo(RuntimeTaskStatus.ERROR);
        assertThat(finished.failure()).contains("boom");
    }

    @Test
    void cancelStopsExecution(@TempDir final Path dir) throws InterruptedException {
        final ChatModel slow = prompt -> {
            try {
                Thread.sleep(10_000);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("late"))));
        };
        final SimpleAgentRuntime runtime = new SimpleAgentRuntime(slow,
                fastProperties(dir), new TaskWorkspace(dir), null, executor);
        final RuntimeTask submitted = runtime.submit(new GoalSpec("g", "", Map.of()), List.of());
        Thread.sleep(50);
        final RuntimeTask cancelled = runtime.control(submitted.taskId(), RuntimeControl.CANCEL);
        assertThat(cancelled.status()).isEqualTo(RuntimeTaskStatus.ABORTED);
        final RuntimeTask finalTask = awaitFinal(runtime, submitted.taskId(), 5_000);
        assertThat(finalTask.status()).isEqualTo(RuntimeTaskStatus.ABORTED);
    }

    @Test
    void unknownTaskControlThrows(@TempDir final Path dir) {
        final SimpleAgentRuntime runtime = new SimpleAgentRuntime(new com.jagent.model.MockChatModel(),
                fastProperties(dir), new TaskWorkspace(dir), null, executor);
        assertThat(runtime.status("missing")).isNull();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> runtime.control("missing", RuntimeControl.PAUSE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void modelResolverRoutesByOption(@TempDir final Path dir) throws InterruptedException {
        final AtomicInteger otherCalls = new AtomicInteger();
        final ChatModel other = prompt -> {
            otherCalls.incrementAndGet();
            return new ChatResponse(List.of(new Generation(new AssistantMessage("from-other"))));
        };
        final ChatModel fallback = prompt ->
                new ChatResponse(List.of(new Generation(new AssistantMessage("from-fallback"))));
        final SimpleAgentRuntime runtime = new SimpleAgentRuntime(fallback,
                fastProperties(dir), new TaskWorkspace(dir),
                name -> "other".equals(name) ? other : null, executor);
        final RuntimeTask task = runtime.submit(new GoalSpec("g", "", Map.of("model", "other")), List.of());
        final RuntimeTask finished = awaitFinal(runtime, task.taskId(), 5_000);
        assertThat(finished.deliverable()).isEqualTo("from-other");
        assertThat(otherCalls.get()).isEqualTo(1);
    }

    /** External {@link ToolCallback}s (e.g. MCP tools) join the same tool loop as runtime tools. */
    @Test
    void executesExternalToolCallbacks(@TempDir final Path dir) throws Exception {
        final AtomicInteger calls = new AtomicInteger();
        final AtomicInteger remoteCalls = new AtomicInteger();
        final SimpleAgentRuntime runtime = new SimpleAgentRuntime(scriptedModel(calls),
                fastProperties(dir), new TaskWorkspace(dir), null, executor);
        final ToolCallback remote = MethodToolCallback.builder()
                .toolDefinition(ToolDefinition.builder()
                        .name("echo")
                        .description("echo")
                        .inputSchema("""
                                {"type":"object","properties":{"text":{"type":"string"}},"required":["text"]}
                                """)
                        .build())
                .toolMethod(EchoTool.class.getMethod("echo", String.class))
                .toolObject(new EchoTool() {
                    @Override
                    public String echo(final String text) {
                        remoteCalls.incrementAndGet();
                        return "remote:" + text;
                    }
                })
                .build();
        final RuntimeTask submitted = runtime.submit(
                new GoalSpec("say hello", "", Map.of()), List.of(), List.of(remote));
        final RuntimeTask finished = awaitFinal(runtime, submitted.taskId(), 5_000);
        assertThat(finished.status()).isEqualTo(RuntimeTaskStatus.DONE);
        assertThat(calls.get()).isEqualTo(1);
        assertThat(remoteCalls.get()).isEqualTo(1);
    }

    /**
     * Context compression: with a tiny token budget the history is summarized after
     * the first tool round; the summarization call is visible to the scripted model
     * and the task still completes.
     */
    @Test
    void compressesHistoryWhenBudgetExceeded(@TempDir final Path dir) throws InterruptedException {
        final AtomicInteger summaryCalls = new AtomicInteger();
        final ChatModel model = prompt -> {
            final List<Message> messages = prompt.getInstructions();
            final boolean summarize = messages.get(0).getMessageType() == MessageType.SYSTEM
                    && messages.get(0).getText().contains("对话摘要器");
            if (summarize) {
                summaryCalls.incrementAndGet();
                return new ChatResponse(List.of(new Generation(new AssistantMessage("compressed"))));
            }
            final boolean feedback = messages.stream()
                    .anyMatch(m -> m.getMessageType() == MessageType.TOOL);
            if (feedback) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("done"))));
            }
            return new ChatResponse(List.of(new Generation(AssistantMessage.builder()
                    .toolCalls(List.of(new AssistantMessage.ToolCall("c1", "function", "echo",
                            "{\"text\":\"hi\"}")))
                    .build())));
        };
        final SimpleAgentRuntime runtime = new SimpleAgentRuntime(model,
                new AgentRuntimeProperties(100, 3, 5L, 2.0d, 20L, 60L, dir.toString(), 20, 2),
                new TaskWorkspace(dir), null, executor);
        final RuntimeTask submitted = runtime.submit(
                new GoalSpec("say hi", "", Map.of()),
                List.of(new EchoTool() {
                    @Override
                    public String echo(final String text) {
                        return "x".repeat(400);
                    }
                }));
        final RuntimeTask finished = awaitFinal(runtime, submitted.taskId(), 5_000);
        assertThat(finished.status()).isEqualTo(RuntimeTaskStatus.DONE);
        assertThat(summaryCalls.get()).isEqualTo(1);
        assertThat(runtime.events(submitted.taskId()))
                .anyMatch(e -> e.summary().contains("上下文压缩"));
    }
}
