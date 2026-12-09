package com.jagent.runtime.tool;

/**
 * Tool-surface marker interface: a task tool exposed to the agent.
 *
 * <p>Implementations keep this contract free of framework dependencies; the runtime
 * adapter maps each tool interface method onto the concrete tool form of the
 * underlying model client. Tool method parameter names are resolved by name from
 * the JSON arguments, so interface methods must be compiled with {@code -parameters}
 * (enabled in the parent POM).
 *
 * <p>Each interface method should declare its metadata through {@link ToolSpec}
 * (description + input JSON schema); {@link #description()} may override the
 * description at runtime, e.g. from an external configuration source.
 */
public interface RuntimeTool {

    /**
     * Tool name (must be unique within one task).
     *
     * @return tool name, defaults to the implementation class simple name
     */
    default String name() {
        return getClass().getSimpleName();
    }

    /**
     * Tool description visible to the model. When non-blank it overrides the
     * {@link ToolSpec#description()} of every method of this tool.
     *
     * @return description text, blank for "use the declared metadata"
     */
    default String description() {
        return "";
    }
}
