package com.jagent.examples.mcp.client;

import com.jagent.examples.mcp.server.EnterpriseApiTools;
import com.jagent.runtime.AgentRuntime;
import com.jagent.runtime.GoalSpec;
import com.jagent.runtime.RuntimeEvent;
import com.jagent.runtime.RuntimeTask;
import com.jagent.runtime.RuntimeTaskStatus;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Full MCP chain offline: the client context boots an in-process MCP server on a
 * fixed test port (test-only server starter) and a scripted model requests the
 * remote tool, so the client → server → tool round trip is verified without an API
 * key or an external process — CI-friendly.
 */
@SpringBootTest(classes = McpClientExample.class, webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT,
        properties = {
                "server.port=18080",
                "spring.ai.mcp.server.protocol=STREAMABLE",
                "spring.ai.mcp.client.initialized=false",
                "spring.ai.mcp.client.streamable-http.connections.enterprise.url=http://localhost:18080" })
@Import({ EnterpriseApiTools.class, MockModelConfiguration.class })
class McpClientIntegrationTest {

    @Autowired
    private AgentRuntime runtime;

    @Autowired
    private SyncMcpToolCallbackProvider mcpTools;

    private RuntimeTask awaitFinal(final String taskId, final long timeoutMs)
            throws InterruptedException {
        final long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            final RuntimeTask task = runtime.status(taskId);
            if (task.status().isFinal()) {
                return task;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("task did not reach a final state: " + runtime.status(taskId));
    }

    @Test
    void mcpToolsResolveAndExecuteThroughRuntime() throws InterruptedException {
        // the MCP client resolved the server's two tools at startup
        assertThat(Arrays.stream(mcpTools.getToolCallbacks()).map(c -> c.getToolDefinition().name()))
                .containsExactlyInAnyOrder("searchKnowledgeBase", "getEmployeeContact");

        final RuntimeTask submitted = runtime.submit(
                new GoalSpec("测试：调用 searchKnowledgeBase 查询「API 网关」并回复结果", "", Map.of()),
                List.of(),
                Arrays.asList(mcpTools.getToolCallbacks()));
        final RuntimeTask finished = awaitFinal(submitted.taskId(), 5_000);
        assertThat(finished.status()).isEqualTo(RuntimeTaskStatus.DONE);
        assertThat(finished.deliverable()).isEqualTo("查询完成");

        // the tool loop really called the remote tool
        assertThat(runtime.events(submitted.taskId()))
                .extracting(RuntimeEvent::kind)
                .contains(RuntimeEvent.Kind.TOOL_CALL);
        assertThat(runtime.events(submitted.taskId()))
                .anyMatch(e -> e.summary().contains("searchKnowledgeBase"));
    }
}
