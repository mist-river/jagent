package com.jagent.examples.mcp.client;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.util.List;

/**
 * Scripted model for the integration test: requests the MCP tool when the goal
 * contains 「测试」, answers with plain text after the tool feedback round. Kept in a
 * top-level configuration class because {@code @SpringBootTest} does not pick up
 * nested {@code @TestConfiguration} classes alongside an explicit {@code classes}
 * attribute.
 */
@TestConfiguration
public class MockModelConfiguration {

    @Bean
    @Primary
    ChatModel scriptedModel() {
        return new ChatModel() {
            @Override
            public ChatResponse call(final Prompt prompt) {
                final boolean feedback = prompt.getInstructions().stream()
                        .anyMatch(m -> m.getMessageType() == MessageType.TOOL);
                final boolean testGoal = prompt.getInstructions().stream()
                        .anyMatch(m -> m.getMessageType() == MessageType.USER
                                && ((Message) m).getText().contains("测试"));
                if (feedback) {
                    return new ChatResponse(List.of(new Generation(new AssistantMessage("查询完成"))));
                }
                if (testGoal) {
                    return new ChatResponse(List.of(new Generation(AssistantMessage.builder()
                            .toolCalls(List.of(new AssistantMessage.ToolCall("c1", "function",
                                    "searchKnowledgeBase", "{\"query\":\"API 网关\"}")))
                            .build())));
                }
                return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
            }
        };
    }
}
