package com.jagent.examples.toolcalling;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.method.MethodToolCallback;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.time.LocalDate;

/**
 * Tool calling, two registration styles:
 * <ol>
 *   <li>{@code @Tool}-annotated POJO via {@code ChatClient.tools(...)} (declarative,
 *       schema auto-generated);</li>
 *   <li>{@link MethodToolCallback} built manually from an interface method with a
 *       hand-written schema (imperative, contract kept under review — the style used
 *       by jagent-runtime's {@code ToolCallbackAdapter}).</li>
 * </ol>
 *
 * <p>Note: method-based callbacks resolve JSON arguments by parameter name, so the
 * interface must be compiled with {@code -parameters}.
 */
@SpringBootApplication
public class ToolCallingExample {

    /** Declarative tool: schema is generated from the method signature. */
    public static class WeatherTools {

        @Tool(description = "查询指定城市今天的天气")
        public String getWeather(final String city) {
            return city + " 今天晴，12~20 摄氏度（示例数据）";
        }
    }

    /** Imperative tool: interface method + hand-written schema. */
    public interface DateTool {

        String today();
    }

    public static final class DateToolImpl implements DateTool {

        @Override
        public String today() {
            return LocalDate.now().toString();
        }
    }

    public static void main(final String[] args) {
        SpringApplication.run(ToolCallingExample.class, args);
    }

    @Bean
    CommandLineRunner run(final ChatModel chatModel) {
        return args -> {
            final ChatClient client = ChatClient.builder(chatModel).build();

            // 1) declarative @Tool registration
            final String weather = client.prompt("北京今天天气怎么样？").tools(new WeatherTools()).call().content();
            System.out.println("== @Tool ==");
            System.out.println(weather);

            // 2) imperative MethodToolCallback registration
            final MethodToolCallback dateCallback = MethodToolCallback.builder()
                    .toolDefinition(ToolDefinition.builder()
                            .name("today")
                            .description("返回今天的日期（ISO-8601）")
                            .inputSchema("""
                                    {"type":"object","properties":{},"required":[]}
                                    """)
                            .build())
                    .toolMethod(DateTool.class.getMethod("today"))
                    .toolObject(new DateToolImpl())
                    .build();
            final String date = client.prompt("今天是几号？请调用工具查询")
                    .options(ToolCallingChatOptions.builder().toolCallbacks(dateCallback))
                    .call().content();
            System.out.println("== MethodToolCallback ==");
            System.out.println(date);
        };
    }
}
