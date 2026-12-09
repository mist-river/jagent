package com.jagent.runtime;

import com.jagent.model.MockChatModel;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.prompt.Prompt;

import static org.assertj.core.api.Assertions.assertThat;

class MockChatModelTest {

    @Test
    void returnsDefaultResponse() {
        final MockChatModel model = new MockChatModel();
        assertThat(model.call(new Prompt("hi")).getResult().getOutput().getText())
                .contains("mock response");
    }

    @Test
    void customResponderSeesConversation() {
        final MockChatModel model = new MockChatModel((messages, options) ->
                messages.stream().filter(m -> m.getMessageType() == MessageType.SYSTEM)
                        .map(m -> m.getText()).findFirst().orElse("none"));
        assertThat(model.call(new Prompt("x")).getResult().getOutput().getText()).isEqualTo("none");
    }
}
