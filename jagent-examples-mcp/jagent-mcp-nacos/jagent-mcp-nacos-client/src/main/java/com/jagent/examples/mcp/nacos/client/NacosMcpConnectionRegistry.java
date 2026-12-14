package com.jagent.examples.mcp.nacos.client;

import com.alibaba.nacos.api.exception.NacosException;
import com.alibaba.nacos.api.naming.NamingService;
import com.alibaba.nacos.api.naming.listener.Event;
import com.alibaba.nacos.api.naming.listener.EventListener;
import com.alibaba.nacos.api.naming.listener.NamingEvent;
import com.alibaba.nacos.api.naming.pojo.Instance;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The core of the Nacos-based discovery: manages the lifecycle of MCP
 * connections by service name instead of a hard-coded URL.
 *
 * <p>On startup it pulls the healthy instances of {@code jagent.mcp.service-name}
 * from Nacos and builds one MCP connection per instance; it subscribes to Nacos
 * naming events, so instances that come up get connected and instances that go
 * away get disconnected without a restart.
 *
 * <p>This is the third article's static configuration
 * ({@code spring.ai.mcp.client.*.connections.*.url}) replaced by a registry:
 * the address is discovered, not configured.
 */
@Component
public class NacosMcpConnectionRegistry implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(NacosMcpConnectionRegistry.class);

    private final NamingService namingService;
    private final String serviceName;
    private final Object lock = new Object();
    /** Instance identity (ip:port) to its MCP connection; guarded by {@link #lock}. */
    private final Map<String, McpSyncClient> clients = new HashMap<>();

    public NacosMcpConnectionRegistry(final NamingService namingService,
            @Value("${jagent.mcp.service-name}") final String serviceName) {
        this.namingService = namingService;
        this.serviceName = serviceName;
    }

    @PostConstruct
    public void start() throws NacosException {
        // Subscribe first, refresh second: no instance change can slip through
        // between the initial pull and the subscription taking effect.
        namingService.subscribe(serviceName, new EventListener() {
            @Override
            public void onEvent(final Event event) {
                if (event instanceof NamingEvent) {
                    log.info("Nacos 实例列表变化（{}），刷新 MCP 连接", serviceName);
                    refresh();
                }
            }
        });
        refresh();
    }

    /**
     * Full reconciliation: the healthy instance list from Nacos is the desired
     * state. New instances get a connection, gone instances get theirs closed.
     */
    public void refresh() {
        try {
            final List<Instance> instances = namingService.selectInstances(serviceName, true);
            final Map<String, Instance> desired = new HashMap<>();
            for (final Instance instance : instances) {
                desired.put(hostPort(instance), instance);
            }
            synchronized (lock) {
                // 1) close connections of instances that went away
                final var it = clients.entrySet().iterator();
                while (it.hasNext()) {
                    final var entry = it.next();
                    if (!desired.containsKey(entry.getKey())) {
                        log.info("实例 {} 已下线，关闭 MCP 连接", entry.getKey());
                        closeQuietly(entry.getValue());
                        it.remove();
                    }
                }
                // 2) connect instances that just came up
                for (final var entry : desired.entrySet()) {
                    if (!clients.containsKey(entry.getKey())) {
                        final McpSyncClient client = connect(entry.getValue());
                        if (client != null) {
                            clients.put(entry.getKey(), client);
                            log.info("实例 {} 上线，MCP 连接建立（serverInfo={}）", entry.getKey(), client.getServerInfo());
                        }
                    }
                }
            }
            log.info("MCP 连接刷新完成：当前 {} 个实例", clients.size());
        }
        catch (final NacosException e) {
            log.error("从 Nacos 刷新实例列表失败（{}）：{}", serviceName, e.getMessage());
        }
    }

    /** Builds a Streamable-HTTP transport against the instance address, then handshakes. */
    private McpSyncClient connect(final Instance instance) {
        final String url = "http://" + instance.getIp() + ":" + instance.getPort() + "/mcp";
        try {
            final HttpClientStreamableHttpTransport transport =
                    HttpClientStreamableHttpTransport.builder(url).build();
            final McpSyncClient client = McpClient.sync(transport).build();
            client.initialize();
            return client;
        }
        catch (final Exception e) {
            log.error("连接实例 {} 失败（{}）：{}", hostPort(instance), url, e.getMessage());
            return null;
        }
    }

    /**
     * Aggregates the tools of all current instances into {@link ToolCallback}s.
     * Called per request, so the tool list always reflects the live instance set.
     */
    public List<ToolCallback> getToolCallbacks() {
        synchronized (lock) {
            if (clients.isEmpty()) {
                return List.of();
            }
            return SyncMcpToolCallbackProvider.syncToolCallbacks(new ArrayList<>(clients.values()));
        }
    }

    public int connectionCount() {
        synchronized (lock) {
            return clients.size();
        }
    }

    public List<String> serverInfos() {
        synchronized (lock) {
            return clients.values().stream()
                    .map(client -> {
                        final var info = client.getServerInfo();
                        return info.name() + "@" + info.version();
                    })
                    .toList();
        }
    }

    private static String hostPort(final Instance instance) {
        return instance.getIp() + ":" + instance.getPort();
    }

    private static void closeQuietly(final McpSyncClient client) {
        try {
            client.close();
        }
        catch (final Exception e) {
            log.warn("关闭 MCP 连接失败：{}", e.getMessage());
        }
    }

    @Override
    public void close() {
        synchronized (lock) {
            clients.values().forEach(NacosMcpConnectionRegistry::closeQuietly);
            clients.clear();
        }
    }
}
