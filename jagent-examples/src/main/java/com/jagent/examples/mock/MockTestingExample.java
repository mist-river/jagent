package com.jagent.examples.mock;

import com.jagent.model.MockChatModel;
import com.jagent.runtime.AgentRuntime;
import com.jagent.runtime.AgentRuntimeProperties;
import com.jagent.runtime.GoalSpec;
import com.jagent.runtime.RuntimeEvent;
import com.jagent.runtime.RuntimeTask;
import com.jagent.runtime.RuntimeTaskStatus;
import com.jagent.runtime.SimpleAgentRuntime;
import com.jagent.runtime.TaskWorkspace;
import com.jagent.runtime.tool.RuntimeTool;
import com.jagent.runtime.tool.ToolSpec;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Mock testing: validate an agent loop offline with a scripted model — the first
 * round requests a tool call, the feedback round returns plain text. No API key and
 * no network required, so this exact pattern belongs in CI.
 *
 * <p>Run:
 * <pre>
 * mvn exec:java -pl jagent-examples -Dexec.mainClass=com.jagent.examples.mock.MockTestingExample
 * </pre>
 */
public final class MockTestingExample {

    /** Tool under test: echoes the input back to the model. */
    public interface EchoTool extends RuntimeTool {

        @ToolSpec(description = "原样返回输入文本", inputSchema = """
                {"type":"object","properties":{"text":{"type":"string"}},"required":["text"]}
                """)
        String echo(String text);
    }

    private MockTestingExample() {
    }

    public static void main(final String[] args) throws InterruptedException {
        // scripted model: tool call first, plain text after tool feedback
        final ChatModel scripted = prompt -> {
            final boolean feedback = prompt.getInstructions().stream()
                    .anyMatch(m -> m.getMessageType() == MessageType.TOOL);
            if (feedback) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("任务完成：mock 验证通过"))));
            }
            return new ChatResponse(List.of(new Generation(AssistantMessage.builder()
                    .toolCalls(List.of(new AssistantMessage.ToolCall("c1", "function", "echo", "{\"text\":\"ping\"}")))
                    .build())));
        };

        final AgentRuntime runtime = new SimpleAgentRuntime(scripted, AgentRuntimeProperties.defaults(),
                new TaskWorkspace(Path.of("data/agent-workspaces")), null,
                Executors.newVirtualThreadPerTaskExecutor());
        final AtomicInteger echoCalls = new AtomicInteger();
        final RuntimeTask submitted = runtime.submit(
                new GoalSpec("调用 echo 工具验证工具循环", "", Map.of()),
                List.of(new EchoTool() {
                    @Override
                    public String echo(final String text) {
                        echoCalls.incrementAndGet();
                        return "echo:" + text;
                    }
                }));

        // drive to a final state, printing events along the way (incremental pull)
        long cursor = 0;
        RuntimeTask task;
        while (!(task = runtime.status(submitted.taskId())).status().isFinal()) {
            for (final RuntimeEvent event : runtime.events(submitted.taskId(), cursor)) {
                cursor = event.sequence();
                System.out.println("[" + event.kind() + "] " + event.summary());
            }
            Thread.sleep(100);
        }
        System.out.println("== 终态 ==");
        System.out.println("status=" + task.status() + ", deliverable=" + task.deliverable());
        System.out.println("echo 调用次数=" + echoCalls.get()
                + "（期望 1：Spring AI 2.x 工具循环由运行时驱动）");
        if (task.status() != RuntimeTaskStatus.COMPLETED || echoCalls.get() != 1) {
            throw new IllegalStateException("mock 验证失败: " + task);
        }
        System.out.println("OK：离线工具循环验证通过");
    }
}
