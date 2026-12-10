package com.jagent.runtime.dag;

import com.jagent.runtime.AgentRuntimeProperties;
import com.jagent.runtime.SimpleAgentRuntime;
import com.jagent.runtime.TaskWorkspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DagExecutorTest {

    private SimpleAgentRuntime runtime(final Path dir, final ChatModel model) {
        return new SimpleAgentRuntime(model,
                new AgentRuntimeProperties(100, 3, 5L, 2.0d, 20L, 60L, dir.toString(), 0, 4),
                new TaskWorkspace(dir), null, Executors.newVirtualThreadPerTaskExecutor());
    }

    /** Scripted model: returns "done:&lt;goal&gt;", records the goal and the received text. */
    private record Scripted(ChatModel model, List<String> goals, List<String> receivedTexts) {
    }

    private Scripted scripted(final String failingGoal) {
        final List<String> goals = new ArrayList<>();
        final List<String> receivedTexts = new ArrayList<>();
        final ChatModel model = prompt -> {
            final Message first = prompt.getInstructions().get(0);
            final String text = first.getText() == null ? "" : first.getText();
            final String goal = text.split("\n")[0];
            synchronized (goals) {
                goals.add(goal);
                receivedTexts.add(text);
            }
            if (goal.equals(failingGoal)) {
                throw new IllegalStateException("boom:" + goal);
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("done:" + goal))));
        };
        return new Scripted(model, goals, receivedTexts);
    }

    @Test
    void executesNodesInDependencyOrderWithUpstreamContext(@TempDir final Path dir) {
        final Scripted scripted = scripted("__never__");
        final DagExecutor executor = new DagExecutor(runtime(dir, scripted.model()));
        final DagPlan plan = DagPlan.builder()
                .node("A", "collect-A")
                .node("B", "outline-B", "A")
                .node("C", "outline-C", "A")
                .node("D", "assemble-D", "B", "C")
                .build();
        final Map<String, DagResult> results = executor.execute(plan, List.of());

        assertThat(results).containsOnlyKeys("A", "B", "C", "D");
        assertThat(results.values()).allMatch(DagResult::ok);
        assertThat(results.get("D").deliverable()).isEqualTo("done:assemble-D");

        // dependency order: A before B/C, B and C before D
        final List<String> order = scripted.goals();
        assertThat(order.indexOf("collect-A")).isLessThan(order.indexOf("outline-B"));
        assertThat(order.indexOf("collect-A")).isLessThan(order.indexOf("outline-C"));
        assertThat(order.indexOf("outline-B")).isLessThan(order.indexOf("assemble-D"));
        assertThat(order.indexOf("outline-C")).isLessThan(order.indexOf("assemble-D"));

        // D's prompt contains the upstream deliverables as context
        final String dText = scripted.receivedTexts().get(order.indexOf("assemble-D"));
        assertThat(dText).contains("done:outline-B", "done:outline-C");
    }

    @Test
    void rejectsCycles(@TempDir final Path dir) {
        final Scripted scripted = scripted("__never__");
        final DagExecutor executor = new DagExecutor(runtime(dir, scripted.model()));
        final DagPlan cyclic = DagPlan.builder()
                .node("X", "x", "Y")
                .node("Y", "y", "X")
                .build();
        assertThatThrownBy(() -> executor.execute(cyclic, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("环");
    }

    @Test
    void skipsDependentsOfFailedNode(@TempDir final Path dir) {
        final Scripted scripted = scripted("fail-A");
        final DagExecutor executor = new DagExecutor(runtime(dir, scripted.model()));
        final DagPlan plan = DagPlan.builder()
                .node("A", "fail-A")
                .node("B", "work-B", "A")
                .node("C", "work-C", "A")
                .build();
        final Map<String, DagResult> results = executor.execute(plan, List.of());

        assertThat(results.get("A").status()).isEqualTo(DagNodeStatus.ERROR);
        assertThat(results.get("B").status()).isEqualTo(DagNodeStatus.SKIPPED);
        assertThat(results.get("C").status()).isEqualTo(DagNodeStatus.SKIPPED);
        assertThat(results.get("B").failure()).contains("上游节点失败: A");
        // dependent nodes never ran
        assertThat(scripted.goals()).containsExactly("fail-A", "fail-A", "fail-A", "fail-A");
    }
}
