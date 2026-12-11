package com.jagent.examples.mcp.client;

import com.jagent.runtime.AgentRuntime;
import com.jagent.runtime.GoalSpec;
import com.jagent.runtime.RuntimeEvent;
import com.jagent.runtime.RuntimeTask;
import com.jagent.runtime.tool.RuntimeTool;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Agent client consuming the MCP server tools through the runtime tool loop.
 *
 * <p>The MCP client starter resolves the tools of every configured connection into
 * {@code SyncMcpToolCallbackProvider}; those {@code ToolCallback}s are handed to the
 * runtime through {@link AgentRuntime#submit(GoalSpec, List, List)} — the same loop
 * that executes local {@link RuntimeTool}s now drives remote MCP tools, so mock and
 * real models behave identically.
 *
 * <p>Set {@code OPENAI_API_KEY} / {@code OPENAI_BASE_URL} for your OpenAI-compatible
 * endpoint, start the server first ({@code jagent-mcp-server}, port 8080), then run:
 * <pre>
 * mvn spring-boot:run -pl jagent-examples-mcp/jagent-mcp-client
 * </pre>
 */
@SpringBootApplication
public class McpClientExample {

    public static void main(final String[] args) {
        SpringApplication.run(McpClientExample.class, args);
    }

    @Bean
    CommandLineRunner run(final AgentRuntime runtime, final SyncMcpToolCallbackProvider mcpTools) {
        return args -> {
            final RuntimeTask submitted = runtime.submit(
                    new GoalSpec("请调用 MCP 工具 searchKnowledgeBase 查询「API 网关」，"
                            + "然后用一句话告诉我查询结果。", "", Map.of()),
                    List.of(),
                    Arrays.asList(mcpTools.getToolCallbacks()));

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
