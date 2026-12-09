package com.jagent.runtime.tool;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares tool metadata on a {@link RuntimeTool} interface method.
 *
 * <p>Retained at runtime and read from the interface method (not from implementing
 * classes, whose parameter names are lost when compiled from lambdas or anonymous
 * classes), so tools keep working with {@code -parameters} compiled interfaces.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ToolSpec {

    /**
     * Default description shown to the model; overridden by a non-blank
     * {@link RuntimeTool#description()}.
     *
     * @return description text
     */
    String description() default "";

    /**
     * Hand-written input JSON schema (object type) for the tool arguments.
     * Kept explicit instead of generated, so the contract is stable and reviewable.
     *
     * @return JSON schema string
     */
    String inputSchema();
}
