package com.jagent.examples.mcp.nacos.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * MCP server registered with Nacos.
 *
 * <p>Compared to {@code McpServerExample} in the jagent-mcp-server module, the
 * MCP part is unchanged: annotation scanning, the tool registry and the
 * {@code POST /mcp} endpoint are still fully auto-configured. The only
 * difference is the addition of {@code spring-cloud-starter-alibaba-nacos-discovery},
 * which registers this instance with Nacos at startup under the service name
 * {@code jagent-mcp-nacos-server} - no code is required for registration.
 *
 * <p>Run any number of instances; each binds a random port (see
 * application.properties) and appears as one instance of the same service in
 * Nacos.
 */
@SpringBootApplication
public class NacosMcpServerExample {

    public static void main(final String[] args) {
        SpringApplication.run(NacosMcpServerExample.class, args);
    }
}
