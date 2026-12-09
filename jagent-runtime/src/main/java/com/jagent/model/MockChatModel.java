package com.jagent.model;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;
import java.util.function.BiFunction;

/**
 * Deterministic mock {@link ChatModel} for offline runs and tests (no external LLM).
 *
 * <p>Spring AI 2.x removed internal tool-execution loops from {@code ChatModel}
 * implementations: a model just returns the raw response. Tool execution therefore
 * belongs to the runtime layer ({@link com.jagent.runtime.SimpleAgentRuntime} drives
 * the loop), which makes mocks trivial — this class only produces deterministic text.
 *
 * <p>Customize responses per prompt with {@link #MockChatModel(Responder)}; the
 * default responder returns a fixed sentence.
 */
public class MockChatModel implements ChatModel {

    /** Custom responder: (messages, options) to response text. */
    @FunctionalInterface
    public interface Responder {

        /**
         * Produce the assistant text for one call.
         *
         * @param messages conversation so far
         * @param options  request options
         * @return assistant response text
         */
        String respond(List<Message> messages, ChatOptions options);
    }

    private static final String DEFAULT_RESPONSE = "This is a deterministic mock response (no external LLM).";

    private final Responder responder;

    public MockChatModel() {
        this((messages, options) -> DEFAULT_RESPONSE);
    }

    public MockChatModel(final Responder responder) {
        this.responder = responder;
    }

    @Override
    public ChatResponse call(final Prompt prompt) {
        final String text = responder.respond(prompt.getInstructions(), prompt.getOptions());
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }
}
