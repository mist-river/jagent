package com.jagent.examples.mcp.registry.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * MCP client that discovers servers through the Nacos MCP registry.
 *
 * <p>Same goal as {@code NacosMcpClientExample} (fourth article), opposite
 * implementation style: there is no Nacos naming code, no connection registry
 * and still no MCP URL. The {@code spring-ai-alibaba-starter-mcp-distributed}
 * starter registers a {@link ToolCallbackProvider} bean
 * ({@code distributedSyncToolCallback}) that resolves the configured service
 * name against the registry and aggregates the tools of the discovered servers
 * - the application only consumes that provider.
 */
@SpringBootApplication
public class JAgentMcpRegistryClientExample implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(JAgentMcpRegistryClientExample.class);

    private final ToolCallbackProvider toolCallbackProvider;
    private final ChatModel chatModel;

    public JAgentMcpRegistryClientExample(
            @Qualifier("distributedSyncToolCallback") final ToolCallbackProvider toolCallbackProvider,
            final ChatModel chatModel) {
        this.toolCallbackProvider = toolCallbackProvider;
        this.chatModel = chatModel;
    }

    public static void main(final String[] args) {
        SpringApplication.run(JAgentMcpRegistryClientExample.class, args);
    }

    @Override
    public void run(final String... args) {
        // 1) what the starter discovered through the registry
        final ToolCallback[] callbacks = toolCallbackProvider.getToolCallbacks();
        log.info("从 Nacos MCP 注册中心发现并汇总的工具（{} 个）：", callbacks.length);
        for (final ToolCallback callback : callbacks) {
            log.info("  {} - {}", callback.getToolDefinition().name(), callback.getToolDefinition().description());
        }

        // 2) one model round-trip over the discovered tools
        final String answer = ChatClient.builder(chatModel).build()
                .prompt("请调用 searchKnowledgeBase 工具查询「API 网关」，然后用一句话告诉我结果。")
                .tools(toolCallbackProvider)
                .call().content();
        log.info("模型回答：{}", answer);
    }
}
