package com.jagent.examples.dag;

import com.jagent.runtime.AgentRuntimeProperties;
import com.jagent.runtime.SimpleAgentRuntime;
import com.jagent.runtime.TaskWorkspace;
import com.jagent.runtime.dag.DagExecutor;
import com.jagent.runtime.dag.DagPlan;
import com.jagent.runtime.dag.DagResult;
import com.jagent.runtime.tool.RuntimeTool;
import com.jagent.runtime.tool.ToolSpec;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * DAG planning: an article is produced by five agent tasks arranged as a DAG —
 * research → outline → section1 + section2 (parallel) → assemble. Every node runs
 * as an independent task on the same runtime and tool surface; upstream deliverables
 * are injected into downstream prompts as context, so no shared conversation is
 * needed. If any node fails, its transitive dependents are marked SKIPPED.
 *
 * <p>Run:
 * <pre>
 * OPENAI_API_KEY=... mvn spring-boot:run -pl jagent-examples \
 *   -Dspring-boot.run.main-class=com.jagent.examples.dag.DagPlanningExample
 * </pre>
 */
@SpringBootApplication
public class DagPlanningExample {

    /** Shared tool surface: every node can look up material for its own section. */
    public interface SearchTool extends RuntimeTool {

        @ToolSpec(description = "检索与给定主题相关的背景资料", inputSchema = """
                {"type":"object","properties":{"topic":{"type":"string","description":"检索主题"}},"required":["topic"]}
                """)
        String search(String topic);
    }

    public static void main(final String[] args) {
        SpringApplication.run(DagPlanningExample.class, args);
    }

    @Bean
    CommandLineRunner run(final ChatModel chatModel) {
        return args -> {
            final SimpleAgentRuntime runtime = new SimpleAgentRuntime(chatModel,
                    new AgentRuntimeProperties(200, 3, 15_000L, 2.0d, 60_000L, 3_600L,
                            "data/agent-workspaces", 0, 4),
                    new TaskWorkspace(Path.of("data/agent-workspaces")), null,
                    Executors.newVirtualThreadPerTaskExecutor());

            final SearchTool tool = topic -> "关于「" + topic + "」的背景资料："
                    + "来自知识库的检索结果，包含定义、发展脉络与典型实践。";

            // research → outline → {section1, section2} → assemble
            final DagPlan plan = DagPlan.builder()
                    .node("research", "研究「AI Agent 的工具调用」主题，"
                            + "收集关键概念、发展脉络与典型实践，输出要点清单。")
                    .node("outline", "基于研究要点，设计一篇技术博客的大纲："
                            + "标题、小标题与每节核心论点。", "research")
                    .node("section1", "根据大纲撰写第一部分：工具调用的原理（先调用工具搜索背景资料）。", "outline")
                    .node("section2", "根据大纲撰写第二部分：工程实践与坑（先调用工具搜索背景资料）。", "outline")
                    .node("assemble", "把两节正文合并润色成一篇完整的博客文章。", "section1", "section2")
                    .build();

            final DagExecutor executor = new DagExecutor(runtime);
            final Map<String, DagResult> results = executor.execute(plan, List.of(tool));

            System.out.println("== DAG 执行结果 ==");
            results.forEach((id, result) -> {
                System.out.println("--- 节点 " + id + " [" + result.status() + "] ---");
                if (result.ok()) {
                    System.out.println("产出：" + result.deliverable());
                } else {
                    System.out.println("原因：" + result.failure());
                }
            });
        };
    }
}
