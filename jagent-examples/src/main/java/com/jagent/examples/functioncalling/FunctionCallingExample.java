package com.jagent.examples.functioncalling;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Function calling with a real model (companion of blog post #1): asked about
 * the weather, the model answers by calling {@code getWeather} — the three-step
 * protocol runs end to end: tool declaration → tool-call intent → tool feedback.
 * The loop is driven by {@link ChatClient}'s built-in {@code ToolCallingAdvisor}.
 *
 * <p>Defaults point at the local llm-proxy (127.0.0.1:8899), so it runs as-is once
 * the proxy is up; override via env vars to reach any OpenAI-compatible endpoint:
 * <pre>
 * mvn spring-boot:run -pl jagent-examples \
 *   -Dspring-boot.run.main-class=com.jagent.examples.functioncalling.FunctionCallingExample
 * </pre>
 */
@SpringBootApplication
public class FunctionCallingExample {

    /** The real tool: registered declaratively via {@code @Tool}. */
    public static class WeatherTools {

        private final AtomicInteger calls = new AtomicInteger();

        private String lastCity;

        @Tool(description = "查询指定城市今天的天气")
        public String getWeather(final String city) {
            calls.incrementAndGet();
            lastCity = city;
            return city + " 今天晴，12~20 摄氏度（示例数据）";
        }
    }

    public static void main(final String[] args) {
        SpringApplication.run(FunctionCallingExample.class, args);
    }

    @Bean
    CommandLineRunner run(final ChatModel chatModel) {
        return args -> {
            final WeatherTools tools = new WeatherTools();

            final String answer = ChatClient.builder(chatModel).build()
                    .prompt("北京今天天气怎么样？")
                    .tools(tools)
                    .call().content();

            System.out.println("answer=" + answer);
            System.out.println("getWeather 调用次数=" + tools.calls.get() + "，城市=" + tools.lastCity);
            if (tools.calls.get() < 1 || !"北京".equals(tools.lastCity)) {
                throw new IllegalStateException("工具调用异常: calls=" + tools.calls.get()
                        + ", lastCity=" + tools.lastCity);
            }
            System.out.println("OK：真实模型三步协议调用完成");
        };
    }
}
