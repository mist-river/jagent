package com.jagent.examples.multimodel;

import com.jagent.runtime.AgentRuntimeProperties;
import com.jagent.runtime.SimpleAgentRuntime;
import com.jagent.runtime.TaskWorkspace;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.function.Function;

/**
 * Multi-model routing: a strong "planner" slot and a fast "generator" slot sharing
 * one OpenAI-compatible endpoint, distinguished by model name and temperature.
 *
 * <p>Two patterns shown:
 * <ol>
 *   <li>{@code ChatClient} instances with per-slot default options (synchronous
 *       calls, suitable for planning);</li>
 *   <li>{@code Function<String, ChatModel>} plugged into
 *       {@link SimpleAgentRuntime} so agent tasks select a slot via the
 *       {@code model} goal option ({@link SimpleAgentRuntime#OPTION_MODEL}).</li>
 * </ol>
 *
 * <p>Configure slots through environment variables:
 * <pre>
 * PLANNER_MODEL=... GENERATOR_MODEL=... OPENAI_API_KEY=... mvn spring-boot:run \
 *   -pl jagent-examples -Dspring-boot.run.main-class=com.jagent.examples.multimodel.MultiModelRoutingExample
 * </pre>
 */
@SpringBootApplication
public class MultiModelRoutingExample {

    public static void main(final String[] args) {
        SpringApplication.run(MultiModelRoutingExample.class, args);
    }

    @Bean
    ChatClient plannerClient(final ChatModel chatModel) {
        final String planner = System.getenv().getOrDefault("PLANNER_MODEL", "gpt-5");
        return ChatClient.builder(chatModel)
                .defaultOptions(OpenAiChatOptions.builder().model(planner).temperature(0.2d))
                .build();
    }

    @Bean
    ChatClient generatorClient(final ChatModel chatModel) {
        final String generator = System.getenv().getOrDefault("GENERATOR_MODEL", "gpt-5-mini");
        return ChatClient.builder(chatModel)
                .defaultOptions(OpenAiChatOptions.builder().model(generator).temperature(0.3d))
                .build();
    }

    @Bean
    CommandLineRunner run(final ChatClient plannerClient, final ChatModel chatModel) {
        return args -> {
            // pattern 1: per-slot clients
            final String plan = plannerClient.prompt("为一篇 Spring AI 多模型路由的文章列出 3 个章节标题，只输出标题")
                    .call().content();
            System.out.println("== planner slot ==");
            System.out.println(plan);

            // pattern 2: runtime model resolver (agent tasks route by goal option)
            final Function<String, ChatModel> resolver = name -> {
                if ("generator".equals(name)) {
                    return chatModel; // generator slot reuses the base model with default options
                }
                return null;
            };
            final SimpleAgentRuntime runtime = new SimpleAgentRuntime(chatModel,
                    AgentRuntimeProperties.defaults(), new TaskWorkspace(Path.of("data/agent-workspaces")),
                    resolver, Executors.newVirtualThreadPerTaskExecutor());
            System.out.println("== runtime routing ==");
            System.out.println("runtime 类型: " + runtime.type() + "（model 选项经 resolver 路由，见 GoalSpec.options）");
            System.out.println("示例选项: " + Map.of(SimpleAgentRuntime.OPTION_MODEL, "generator"));
        };
    }
}
