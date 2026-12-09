package com.jagent.config;

import com.jagent.runtime.AgentRuntime;
import com.jagent.runtime.AgentRuntimeProperties;
import com.jagent.runtime.SimpleAgentRuntime;
import com.jagent.runtime.TaskWorkspace;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import java.nio.file.Path;
import java.util.concurrent.Executors;

/**
 * Runtime auto-configuration: wires {@link SimpleAgentRuntime} when a single
 * {@link ChatModel} bean exists (the provider's own auto-configuration supplies it in
 * real mode; a mock bean supplies it in offline/test mode).
 *
 * <p>Consumers needing model routing or a custom executor build
 * {@link SimpleAgentRuntime} themselves; the {@link ConditionalOnMissingBean} guard
 * keeps both paths exclusive.
 */
@AutoConfiguration
@EnableConfigurationProperties(AgentRuntimeProperties.class)
public class JAgentAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public TaskWorkspace taskWorkspace(final AgentRuntimeProperties properties) {
        return new TaskWorkspace(Path.of(properties.workspaceDir()));
    }

    @Bean
    @ConditionalOnMissingBean(AgentRuntime.class)
    @ConditionalOnBean(ChatModel.class)
    public SimpleAgentRuntime agentRuntime(final ChatModel chatModel,
            final AgentRuntimeProperties properties, final TaskWorkspace workspaces) {
        return new SimpleAgentRuntime(chatModel, properties, workspaces,
                null, Executors.newVirtualThreadPerTaskExecutor());
    }
}
