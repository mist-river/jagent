package com.jagent.examples.agent;

import com.jagent.runtime.AgentRuntime;
import com.jagent.runtime.GoalSpec;
import com.jagent.runtime.RuntimeEvent;
import com.jagent.runtime.RuntimeTask;
import com.jagent.runtime.SimpleAgentRuntime;
import com.jagent.runtime.tool.RuntimeTool;
import com.jagent.runtime.tool.ToolSpec;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.util.List;
import java.util.Map;

/**
 * jagent-runtime quickstart: a real model, one custom tool, goal + tools submitted
 * to the {@link AgentRuntime}, events printed, deliverable returned.
 *
 * <p>The runtime owns the tool-call loop, retry backoff and the event stream; you
 * only supply the goal, the tool surface and the model (auto-wired here from the
 * OpenAI-compatible configuration).
 *
 * <p>Run:
 * <pre>
 * OPENAI_API_KEY=... mvn spring-boot:run -pl jagent-examples \
 *   -Dspring-boot.run.main-class=com.jagent.examples.agent.AgentRuntimeQuickstartExample
 * </pre>
 */
@SpringBootApplication
public class AgentRuntimeQuickstartExample {

    /** Custom tool: date lookup, declared with a hand-written schema. */
    public interface TodayTool extends RuntimeTool {

        @ToolSpec(description = "返回今天的日期（ISO-8601）", inputSchema = """
                {"type":"object","properties":{},"required":[]}
                """)
        String today();
    }

    public static void main(final String[] args) {
        SpringApplication.run(AgentRuntimeQuickstartExample.class, args);
    }

    @Bean
    CommandLineRunner run(final AgentRuntime runtime) {
        return args -> {
            final RuntimeTask submitted = runtime.submit(
                    new GoalSpec("请调用 today 工具查询今天的日期，然后用一句话告诉我今天几号。",
                            "", Map.of()),
                    List.of(new TodayTool() {
                        @Override
                        public String today() {
                            return java.time.LocalDate.now().toString();
                        }
                    }));

            long cursor = 0;
            RuntimeTask task;
            while (!(task = runtime.status(submitted.taskId())).status().isFinal()) {
                for (final RuntimeEvent event : runtime.events(submitted.taskId(), cursor)) {
                    cursor = event.sequence();
                    System.out.println("[" + event.kind() + "] " + event.summary());
                }
                Thread.sleep(200);
            }
            System.out.println("== 终态 ==");
            System.out.println("status=" + task.status());
            if (task.failure() != null) {
                System.out.println("failure=" + task.failure());
            } else {
                System.out.println("deliverable=" + task.deliverable());
            }
            System.out.println("运行时类型=" + runtime.type() + "（期望 simple）");
        };
    }
}
