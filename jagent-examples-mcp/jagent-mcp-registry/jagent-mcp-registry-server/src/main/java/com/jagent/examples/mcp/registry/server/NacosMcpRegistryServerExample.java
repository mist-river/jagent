package com.jagent.examples.mcp.registry.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * MCP server with registry-based tool discovery.
 *
 * <p>Compared with {@code NacosMcpServerExample} (plain service registration),
 * this example additionally publishes its <em>tool metadata</em>: on startup the
 * {@code spring-ai-alibaba-starter-mcp-registry} starter listens for the
 * webserver-initialized event, collects the tools of the running MCP server and
 * pushes them (names, descriptions, JSON schemas) to the Nacos MCP registry.
 *
 * <p>Nothing in this class does any registration work - the whole difference
 * lives in the dependency and the {@code spring.ai.alibaba.mcp.nacos.*} config.
 */
@SpringBootApplication
public class NacosMcpRegistryServerExample {

    public static void main(final String[] args) {
        SpringApplication.run(NacosMcpRegistryServerExample.class, args);
    }
}
