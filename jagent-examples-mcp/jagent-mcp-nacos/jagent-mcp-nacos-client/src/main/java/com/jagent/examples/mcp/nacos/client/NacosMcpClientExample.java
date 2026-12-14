package com.jagent.examples.mcp.nacos.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.util.List;
import java.util.concurrent.CountDownLatch;

/**
 * MCP client that discovers the server through Nacos.
 *
 * <p>There is no MCP URL anywhere in this application - the connection registry
 * pulls instances from Nacos by service name. The flow:
 * <ol>
 * <li>print the discovered instances and their aggregated tool list;</li>
 * <li>let the model answer one question using the MCP tools;</li>
 * <li>stay alive so you can start/stop server instances and watch the
 * connection refresh logs (subscription to Nacos naming events).</li>
 * </ol>
 *
 * <p>To demonstrate: start one server instance before this client; after the
 * client prints its tool list, start a second server instance - a new
 * connection appears within seconds; stop it - the connection closes.
 */
@SpringBootApplication
public class NacosMcpClientExample implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(NacosMcpClientExample.class);

    private final NacosMcpConnectionRegistry registry;
    private final ChatModel chatModel;

    public NacosMcpClientExample(final NacosMcpConnectionRegistry registry, final ChatModel chatModel) {
        this.registry = registry;
        this.chatModel = chatModel;
    }

    public static void main(final String[] args) {
        SpringApplication.run(NacosMcpClientExample.class, args);
    }

    @Override
    public void run(final String... args) throws Exception {
        // 1) what the registry discovered from Nacos
        log.info("从 Nacos 发现的 MCP server 实例：{} 个（{}）",
                registry.connectionCount(), registry.serverInfos());
        final List<ToolCallback> callbacks = registry.getToolCallbacks();
        log.info("汇总的 MCP 工具（{} 个）：", callbacks.size());
        for (final ToolCallback callback : callbacks) {
            log.info("  {} - {}", callback.getToolDefinition().name(), callback.getToolDefinition().description());
        }

        // 2) one model round-trip over the discovered tools
        final String answer = ChatClient.builder(chatModel).build()
                .prompt("请调用 searchKnowledgeBase 工具查询「API 网关」，然后用一句话告诉我结果。")
                .tools(callbacks.toArray(new ToolCallback[0]))
                .call().content();
        log.info("模型回答：{}", answer);

        // 3) stay alive: start/stop server instances to watch the refresh logs
        log.info("保持运行中。现在再启动/停止一个 MCP server 实例，观察连接刷新日志；Ctrl+C 退出。");
        new CountDownLatch(1).await();
    }
}
