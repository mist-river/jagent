package com.jagent.examples.context;

import com.jagent.runtime.AgentRuntimeProperties;
import com.jagent.runtime.GoalSpec;
import com.jagent.runtime.RuntimeEvent;
import com.jagent.runtime.RuntimeTask;
import com.jagent.runtime.SimpleAgentRuntime;
import com.jagent.runtime.TaskWorkspace;
import com.jagent.runtime.tool.RuntimeTool;
import com.jagent.runtime.tool.ToolSpec;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Context compression: a small token budget ({@code maxContextTokens}) makes the
 * runtime summarize the message history once it overflows, keeping only the recent
 * tail ({@code compressionKeepLast}) verbatim.
 *
 * <p>The task queries three long document chunks, so every feedback round pushes the
 * history over the budget; watch the event stream for 「上下文压缩」 entries. The
 * compression call itself goes to the same model (summarizer prompt).
 *
 * <p>Run:
 * <pre>
 * OPENAI_API_KEY=... mvn spring-boot:run -pl jagent-examples \
 *   -Dspring-boot.run.main-class=com.jagent.examples.context.ContextCompressionExample
 * </pre>
 */
@SpringBootApplication
public class ContextCompressionExample {

    /** Fake document store: every lookup returns a long chunk to drive the budget up. */
    public interface DocTool extends RuntimeTool {

        @ToolSpec(description = "查询文档库，返回与关键词相关的文档片段（较长）", inputSchema = """
                {"type":"object","properties":{"keyword":{"type":"string","description":"检索关键词"}},"required":["keyword"]}
                """)
        String searchDocs(String keyword);
    }

    public static void main(final String[] args) {
        SpringApplication.run(ContextCompressionExample.class, args);
    }

    @Bean
    CommandLineRunner run(final ChatModel chatModel) {
        return args -> {
            // built manually to set the compression knobs (auto-configuration would
            // take them from jagent.agent.* properties instead)
            final AgentRuntimeProperties properties = new AgentRuntimeProperties(
                    200, 3, 15_000L, 2.0d, 60_000L, 3_600L,
                    "data/agent-workspaces",
                    100,   // maxContextTokens: tiny budget so compression triggers
                    2);    // compressionKeepLast: recent tail window
            final SimpleAgentRuntime runtime = new SimpleAgentRuntime(chatModel, properties,
                    new TaskWorkspace(Path.of("data/agent-workspaces")), null,
                    Executors.newVirtualThreadPerTaskExecutor());

            final RuntimeTask submitted = runtime.submit(
                    new GoalSpec("依次查询「网关」「限流」「鉴权」三个文档片段，"
                            + "最后用三句话总结它们的共同主题。", "", Map.of()),
                    List.of(new DocTool() {
                        @Override
                        public String searchDocs(final String keyword) {
                            return keyword + " 相关文档片段：" + "这是一段较长的文档内容，用于快速撑大对话上下文。".repeat(8);
                        }
                    }));

            long cursor = 0;
            RuntimeTask task;
            while (!(task = runtime.status(submitted.taskId())).status().isFinal()) {
                for (final RuntimeEvent event : runtime.events(submitted.taskId(), cursor)) {
                    cursor = event.sequence();
                    System.out.println("[" + event.kind() + "] " + event.summary());
                }
                Thread.sleep(200);
            }
            System.out.println("== 终态 ==");
            System.out.println("status=" + task.status());
            if (task.failure() != null) {
                System.out.println("failure=" + task.failure());
            } else {
                System.out.println("deliverable=" + task.deliverable());
            }
        };
    }
}
