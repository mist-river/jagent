package com.jagent.runtime;

import com.jagent.runtime.tool.RuntimeTool;
import com.jagent.runtime.tool.ToolSpec;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ToolCallbackAdapterTest {

    public interface EchoTool extends RuntimeTool {

        @ToolSpec(description = "Echo the input", inputSchema = """
                {"type":"object","properties":{"text":{"type":"string"}},"required":["text"]}
                """)
        String echo(String text);
    }

    public interface TwoTools extends RuntimeTool {

        @ToolSpec(inputSchema = """
                {"type":"object","properties":{"a":{"type":"string"}},"required":["a"]}
                """)
        String first(String a);

        @ToolSpec(description = "second tool", inputSchema = """
                {"type":"object","properties":{"b":{"type":"integer"}},"required":["b"]}
                """)
        String second(int b);
    }

    /** Implementation through a lambda-style anonymous class (parameter names not retained on the class). */
    private static final EchoTool ECHO = new EchoTool() {
        @Override
        public String echo(final String text) {
            return "echo:" + text;
        }
    };

    @Test
    void mapsInterfaceMethodsWithHandWrittenSchema() {
        final List<ToolCallback> callbacks = ToolCallbackAdapter.adapt(ECHO);
        assertThat(callbacks).hasSize(1);
        final ToolCallback callback = callbacks.get(0);
        assertThat(callback.getToolDefinition().name()).isEqualTo("echo");
        assertThat(callback.getToolDefinition().description()).isEqualTo("Echo the input");
        assertThat(callback.getToolDefinition().inputSchema()).contains("\"text\"");
        // interface-method reflection keeps parameter names: the JSON argument is resolved by name;
        // Spring AI 2.1 ToolCallback.call returns the JSON-encoded result
        assertThat(callback.call("{\"text\":\"hi\"}")).contains("echo:hi");
    }

    @Test
    void mapsEveryMethodOfAMultiToolInterface() {
        final TwoTools tool = new TwoTools() {
            @Override
            public String first(final String a) {
                return "first:" + a;
            }

            @Override
            public String second(final int b) {
                return "second:" + b;
            }
        };
        final List<ToolCallback> callbacks = ToolCallbackAdapter.adapt(tool);
        assertThat(callbacks).hasSize(2);
        assertThat(callbacks).extracting(c -> c.getToolDefinition().name())
                .containsExactlyInAnyOrder("first", "second");
        final ToolCallback first = callbacks.stream()
                .filter(c -> c.getToolDefinition().name().equals("first")).findFirst().orElseThrow();
        final ToolCallback second = callbacks.stream()
                .filter(c -> c.getToolDefinition().name().equals("second")).findFirst().orElseThrow();
        assertThat(first.call("{\"a\":\"x\"}")).contains("first:x");
        assertThat(second.call("{\"b\":7}")).contains("second:7");
    }

    @Test
    void runtimeDescriptionOverridesToolSpec() {
        final EchoTool tool = new EchoTool() {
            @Override
            public String echo(final String text) {
                return text;
            }

            @Override
            public String description() {
                return "runtime description";
            }
        };
        assertThat(ToolCallbackAdapter.adapt(tool).get(0).getToolDefinition().description())
                .isEqualTo("runtime description");
    }

    @Test
    void rejectsToolWithoutSchema() {
        final RuntimeTool bare = new RuntimeTool() {
        };
        assertThatThrownBy(() -> ToolCallbackAdapter.adapt(bare))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no tool method found");
    }
}
