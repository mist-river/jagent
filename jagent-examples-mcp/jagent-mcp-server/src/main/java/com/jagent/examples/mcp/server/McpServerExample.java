package com.jagent.examples.mcp.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * MCP server exposing simulated enterprise systems as tools.
 *
 * <p>The MCP server starter auto-configuration scans beans for MCP annotations and
 * registers the tools over Streamable-HTTP at {@code POST /mcp}. No model is
 * involved here: this process only serves tools, any MCP client (IDE, CLI, another
 * agent) can discover and call them.
 *
 * <p>Run:
 * <pre>
 * mvn spring-boot:run -pl jagent-examples-mcp/jagent-mcp-server
 * </pre>
 */
@SpringBootApplication
public class McpServerExample {

    public static void main(final String[] args) {
        SpringApplication.run(McpServerExample.class, args);
    }
}
