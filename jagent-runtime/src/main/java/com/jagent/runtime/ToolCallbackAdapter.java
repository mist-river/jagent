package com.jagent.runtime;

import com.jagent.runtime.tool.RuntimeTool;
import com.jagent.runtime.tool.ToolSpec;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.method.MethodToolCallback;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * Tool-surface to Spring AI {@link ToolCallback} mapping.
 *
 * <p>Every tool interface method is mapped to one {@link MethodToolCallback}; the
 * runtime stays independent of any annotation-driven tool registration. Methods are
 * resolved on the <b>interface</b> (not the implementation class): Spring AI reads
 * JSON arguments by parameter name, and lambda / anonymous implementations lose
 * parameter names at compile time while interface methods keep them with
 * {@code -parameters}.
 *
 * <p>Metadata resolution per method:
 * <ol>
 *   <li>description: non-blank {@link RuntimeTool#description()} (runtime-configurable,
 *       applies to the whole tool instance) overrides {@link ToolSpec#description()},
 *       which in turn overrides the method name;</li>
 *   <li>input schema: the hand-written {@link ToolSpec#inputSchema()} is required.</li>
 * </ol>
 */
public final class ToolCallbackAdapter {

    private ToolCallbackAdapter() {
    }

    /**
     * Map one tool-surface implementation onto its ToolCallback list (one callback
     * per interface method; an implementation may realize several tool interfaces).
     *
     * @param tool tool implementation
     * @return tool callbacks (never empty; an empty tool surface is a contract error)
     * @throws IllegalArgumentException no tool method found, or a method lacks its schema
     */
    public static List<ToolCallback> adapt(final RuntimeTool tool) {
        final List<ToolCallback> callbacks = new ArrayList<>();
        for (final Class<?> iface : tool.getClass().getInterfaces()) {
            if (!RuntimeTool.class.isAssignableFrom(iface) || iface == RuntimeTool.class) {
                continue;
            }
            for (final Method method : iface.getDeclaredMethods()) {
                if (method.isDefault() || Modifier.isStatic(method.getModifiers())) {
                    continue;
                }
                callbacks.add(callback(tool, method));
            }
        }
        if (callbacks.isEmpty()) {
            throw new IllegalArgumentException(
                    "no tool method found on " + tool.getClass().getName()
                            + " (implement a RuntimeTool sub-interface with @ToolSpec methods)");
        }
        return callbacks;
    }

    private static ToolCallback callback(final RuntimeTool tool, final Method method) {
        final ToolSpec spec = method.getAnnotation(ToolSpec.class);
        if (spec == null || spec.inputSchema().isBlank()) {
            throw new IllegalArgumentException(
                    "tool method " + method.getDeclaringClass().getName() + "#" + method.getName()
                            + " must declare a non-blank @ToolSpec inputSchema");
        }
        final String description = tool.description() != null && !tool.description().isBlank()
                ? tool.description()
                : spec.description();
        return MethodToolCallback.builder()
                .toolDefinition(ToolDefinition.builder()
                        .name(method.getName())
                        .description(description == null || description.isBlank()
                                ? method.getName() : description)
                        .inputSchema(spec.inputSchema())
                        .build())
                .toolMethod(method)
                .toolObject(tool)
                .build();
    }
}
