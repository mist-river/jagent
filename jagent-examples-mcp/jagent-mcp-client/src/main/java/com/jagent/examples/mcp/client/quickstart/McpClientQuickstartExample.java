package com.jagent.examples.mcp.client.quickstart;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/**
 * Minimal MCP client: connect to the MCP server, print the discovered tools and
 * answer one question with the model calling a remote MCP tool.
 *
 * <p>This is the smallest closed loop of MCP — no agent runtime involved:
 * <ol>
 *   <li>the MCP client starter resolves the server's tools at startup
 *       (tools/list over Streamable-HTTP);</li>
 *   <li>the discovered {@link ToolCallback}s are handed to {@link ChatClient}
 *       like any local tool;</li>
 *   <li>the model calls the remote tool and the answer comes back.</li>
 * </ol>
 *
 * <p>Set {@code OPENAI_API_KEY} / {@code OPENAI_BASE_URL} for your OpenAI-compatible
 * endpoint, start the server first ({@code jagent-mcp-server}, port 8080), then run:
 * <pre>
 * mvn spring-boot:run -pl jagent-examples-mcp/jagent-mcp-client \
 *   -Dspring-boot.run.main-class=com.jagent.examples.mcp.client.quickstart.McpClientQuickstartExample
 * </pre>
 */
@SpringBootApplication
public class McpClientQuickstartExample {

    public static void main(final String[] args) {
        SpringApplication.run(McpClientQuickstartExample.class, args);
    }

    @Bean
    CommandLineRunner quickstart(final ChatModel chatModel, final SyncMcpToolCallbackProvider mcpTools) {
        return args -> {
            // 1) what did the client discover from the server?
            final ToolCallback[] callbacks = mcpTools.getToolCallbacks();
            System.out.println("== 发现的 MCP 工具（" + callbacks.length + " 个） ==");
            for (final ToolCallback callback : callbacks) {
                System.out.println("  " + callback.getToolDefinition().name()
                        + " - " + callback.getToolDefinition().description());
            }

            // 2) ask the model; it decides to call the remote MCP tool
            final String answer = ChatClient.builder(chatModel).build()
                    .prompt("请调用 searchKnowledgeBase 工具查询「API 网关」，然后用一句话告诉我结果。")
                    .tools((Object[]) callbacks)
                    .call().content();
            System.out.println("== 回答 ==");
            System.out.println(answer);
        };
    }
}
