package com.jagent.runtime;

import com.jagent.runtime.tool.RuntimeTool;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/**
 * Default {@link AgentRuntime} implementation: a self-contained agent run on top of
 * a Spring AI {@link ChatModel} client.
 *
 * <p>Execution model (single agent loop per task):
 * <ol>
 *   <li>the goal (plus context) is sent as one user message;</li>
 *   <li>the tool-call loop runs until the model returns plain text: tool calls in
 *       the response are resolved against the registered tools, invoked reflectively
 *       (interface methods), and fed back as {@link ToolResponseMessage};</li>
 *   <li>failed LLM calls retry with exponential backoff before the task is ERROR;</li>
 *   <li>pause / resume / cancel are cooperative: checked between rounds (a canceled
 *       task also wakes from backoff sleeps).</li>
 * </ol>
 *
 * <p>Spring AI 2.x removed internal tool-execution loops from {@code ChatModel}
 * implementations, so this loop is the only place tools execute — for both real and
 * mock models, which keeps behavior uniform across modes.
 *
 * <p>Model routing: an optional {@code Function<String, ChatModel>} resolves the
 * {@link #OPTION_MODEL} goal option; without a resolver the injected model is used
 * for every task.
 */
public class SimpleAgentRuntime implements AgentRuntime {

    /** Runtime type identifier. */
    public static final String TYPE = "simple";

    /** GoalSpec.options key that selects a model through the model resolver. */
    public static final String OPTION_MODEL = "model";

    private static final int ARG_SUMMARY_MAX = 200;

    private final ChatModel chatModel;

    private final Function<String, ChatModel> modelResolver;

    private final AgentRuntimeProperties properties;

    private final ExecutorService executor;

    private final TaskWorkspace workspaces;

    private final EventJournal journal = new EventJournal();

    private final Map<String, TaskState> tasks = new ConcurrentHashMap<>();

    /**
     * @param chatModel    default chat model for task execution
     * @param properties   runtime tuning knobs
     * @param workspaces   task workspace manager
     */
    public SimpleAgentRuntime(final ChatModel chatModel, final AgentRuntimeProperties properties,
            final TaskWorkspace workspaces) {
        this(chatModel, properties, workspaces, null, Executors.newVirtualThreadPerTaskExecutor());
    }

    /**
     * Full constructor with optional model routing and executor.
     *
     * @param chatModel     default chat model
     * @param properties    runtime tuning knobs
     * @param workspaces    task workspace manager
     * @param modelResolver resolves {@link #OPTION_MODEL} option values to models
     *                      (null = single-model mode)
     * @param executor      executor driving task loops (caller-owned, e.g. a virtual
     *                      thread executor)
     */
    public SimpleAgentRuntime(final ChatModel chatModel, final AgentRuntimeProperties properties,
            final TaskWorkspace workspaces, final Function<String, ChatModel> modelResolver,
            final ExecutorService executor) {
        this.chatModel = chatModel;
        this.modelResolver = modelResolver;
        this.properties = properties;
        this.workspaces = workspaces;
        this.executor = executor;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public RuntimeTask submit(final GoalSpec goal, final List<RuntimeTool> tools) {
        return submit(goal, tools, List.of());
    }

    @Override
    public RuntimeTask submit(final GoalSpec goal, final List<RuntimeTool> tools,
            final List<ToolCallback> externalCallbacks) {
        final String taskId = UUID.randomUUID().toString();
        final TaskState state = new TaskState(taskId, goal);
        tasks.put(taskId, state);
        workspaces.taskDir(taskId);
        journal.append(taskId, RuntimeEvent.Kind.STEP, "任务已提交");
        executor.submit(new AgentExecutor(state, tools,
                externalCallbacks == null ? List.of() : List.copyOf(externalCallbacks)));
        return state.snapshot();
    }

    @Override
    public List<RuntimeEvent> events(final String taskId) {
        return journal.events(taskId);
    }

    @Override
    public List<RuntimeEvent> events(final String taskId, final long afterSequence) {
        return journal.events(taskId, afterSequence);
    }

    @Override
    public RuntimeTask control(final String taskId, final RuntimeControl control) {
        final TaskState state = tasks.get(taskId);
        if (state == null) {
            throw new IllegalArgumentException("任务不存在: " + taskId);
        }
        state.apply(control, this);
        return state.snapshot();
    }

    @Override
    public RuntimeTask status(final String taskId) {
        final TaskState state = tasks.get(taskId);
        return state == null ? null : state.snapshot();
    }

    @Override
    public Optional<Path> workspaceDir(final String taskId) {
        return Optional.ofNullable(tasks.get(taskId)).map(t -> workspaces.taskDir(taskId));
    }

    /** Resume an ERROR task by re-running its loop (fresh messages, same workspace). */
    private void rerun(final TaskState state) {
        executor.submit(new AgentExecutor(state, state.tools, state.externalCallbacks));
    }

    /**
     * Mutable task state shared between the runtime front (status/control) and the
     * executor thread; synchronized on {@link #monitor}.
     */
    static final class TaskState {

        private final String taskId;

        private final GoalSpec goal;

        private final long createdAt;

        private volatile RuntimeTaskStatus status = RuntimeTaskStatus.PLANNING;

        private volatile String failure;

        private volatile String deliverable;

        private volatile long updatedAt = System.currentTimeMillis();

        private boolean paused;

        private boolean cancelled;

        private boolean running;

        private List<RuntimeTool> tools = List.of();

        private List<ToolCallback> externalCallbacks = List.of();

        private final Object monitor = new Object();

        TaskState(final String taskId, final GoalSpec goal) {
            this.taskId = taskId;
            this.goal = goal;
            this.createdAt = System.currentTimeMillis();
        }

        RuntimeTask snapshot() {
            synchronized (monitor) {
                return new RuntimeTask(taskId, goal, status, failure, deliverable, createdAt, updatedAt);
            }
        }

        void attachTools(final List<RuntimeTool> taskTools) {
            synchronized (monitor) {
                this.tools = taskTools;
            }
        }

        void attachExternalCallbacks(final List<ToolCallback> callbacks) {
            synchronized (monitor) {
                this.externalCallbacks = callbacks;
            }
        }

        void markRunning() {
            synchronized (monitor) {
                running = true;
                status = RuntimeTaskStatus.EXECUTING;
                updatedAt = System.currentTimeMillis();
            }
        }

        void markEnded() {
            synchronized (monitor) {
                running = false;
                paused = false;
            }
        }

        void complete(final String text) {
            synchronized (monitor) {
                deliverable = text;
                status = RuntimeTaskStatus.DONE;
                updatedAt = System.currentTimeMillis();
            }
        }

        void fail(final String reason) {
            synchronized (monitor) {
                failure = reason;
                status = RuntimeTaskStatus.ERROR;
                updatedAt = System.currentTimeMillis();
            }
        }

        void apply(final RuntimeControl control, final SimpleAgentRuntime runtime) {
            synchronized (monitor) {
                switch (control) {
                    case PAUSE -> {
                        if (status == RuntimeTaskStatus.PLANNING || status == RuntimeTaskStatus.EXECUTING) {
                            paused = true;
                            status = RuntimeTaskStatus.SUSPENDED;
                            updatedAt = System.currentTimeMillis();
                        }
                    }
                    case RESUME -> {
                        if (status == RuntimeTaskStatus.SUSPENDED) {
                            paused = false;
                            status = RuntimeTaskStatus.EXECUTING;
                            updatedAt = System.currentTimeMillis();
                            monitor.notifyAll();
                        } else if (status == RuntimeTaskStatus.ERROR) {
                            status = RuntimeTaskStatus.EXECUTING;
                            updatedAt = System.currentTimeMillis();
                            runtime.rerun(this);
                        }
                    }
                    case CANCEL -> {
                        if (!status.isFinal()) {
                            cancelled = true;
                            status = RuntimeTaskStatus.ABORTED;
                            updatedAt = System.currentTimeMillis();
                            monitor.notifyAll();
                        }
                    }
                    default -> throw new IllegalArgumentException("unsupported control: " + control);
                }
            }
        }
    }

    /**
     * One task loop: tool-call round trip, retry backoff, cooperative pause/cancel.
     * Executed on the runtime's executor; {@link #rerun(TaskState)} reuses this class
     * for resume-after-failure runs.
     */
    final class AgentExecutor implements Runnable {

        private final TaskState state;

        private final List<RuntimeTool> tools;

        private final List<ToolCallback> externalCallbacks;

        AgentExecutor(final TaskState state, final List<RuntimeTool> tools,
                final List<ToolCallback> externalCallbacks) {
            this.state = state;
            this.tools = tools;
            this.externalCallbacks = externalCallbacks;
        }

        @Override
        public void run() {
            state.attachTools(tools);
            state.attachExternalCallbacks(externalCallbacks);
            state.markRunning();
            final long deadline = properties.taskTimeoutSeconds() > 0
                    ? System.currentTimeMillis() + properties.taskTimeoutSeconds() * 1000L
                    : Long.MAX_VALUE;
            try {
                final ChatModel model = resolveModel();
                final List<ToolCallback> callbacks = new ArrayList<>();
                for (final RuntimeTool tool : tools) {
                    callbacks.addAll(ToolCallbackAdapter.adapt(tool));
                }
                callbacks.addAll(externalCallbacks);
                final Map<String, ToolCallback> byName = new HashMap<>();
                for (final ToolCallback callback : callbacks) {
                    byName.put(callback.getToolDefinition().name(), callback);
                }
                final ChatOptions options = buildOptions(model, callbacks);
                final List<Message> messages = new ArrayList<>();
                messages.add(userMessage(state.goal));
                int iterations = 0;
                int attempts = 0;
                journal.append(state.taskId, RuntimeEvent.Kind.STEP, "执行开始");
                while (true) {
                    if (pauseAndCancelCheck()) {
                        return;
                    }
                    try {
                        final ChatResponse response = model.call(new Prompt(messages, options));
                        attempts = 0;
                        final AssistantMessage output = (AssistantMessage) response.getResult().getOutput();
                        if (response.hasToolCalls()) {
                            messages.add(output);
                            final List<ToolResponseMessage.ToolResponse> results = new ArrayList<>();
                            for (final AssistantMessage.ToolCall call : output.getToolCalls()) {
                                final ToolCallback callback = byName.get(call.name());
                                journal.append(state.taskId, RuntimeEvent.Kind.TOOL_CALL,
                                        call.name() + " " + summarize(call.arguments()));
                                results.add(new ToolResponseMessage.ToolResponse(
                                        call.id(), call.name(), invoke(callback, call)));
                            }
                            messages.add(ToolResponseMessage.builder().responses(results).build());
                            maybeCompress(messages, model);
                        } else {
                            state.complete(output.getText() == null ? "" : output.getText());
                            workspaces.saveCheckpoint(state.taskId, state.snapshot());
                            journal.append(state.taskId, RuntimeEvent.Kind.STEP, "执行完成");
                            return;
                        }
                    } catch (final Exception e) {
                        attempts++;
                        if (attempts > properties.retries()) {
                            final String reason = "LLM 调用失败（重试 " + properties.retries() + " 次后放弃）: " + e.getMessage();
                            state.fail(reason);
                            workspaces.saveCheckpoint(state.taskId, state.snapshot());
                            journal.append(state.taskId, RuntimeEvent.Kind.STEP, "失败: " + reason);
                            return;
                        }
                        final long backoff = backoffMs(attempts);
                        journal.append(state.taskId, RuntimeEvent.Kind.STEP,
                                "调用失败（第 " + attempts + "/" + properties.retries() + " 次）: " + e.getMessage()
                                        + "，退避 " + backoff + "ms 后重试");
                        if (waitInterruptibly(backoff) && cancelledCheck()) {
                            return;
                        }
                    }
                    if (++iterations >= properties.maxIterations()) {
                        state.fail("工具循环超过上限（" + properties.maxIterations() + " 轮）");
                        return;
                    }
                    if (System.currentTimeMillis() > deadline) {
                        state.fail("任务超时（" + properties.taskTimeoutSeconds() + "s）");
                        return;
                    }
                }
            } catch (final Throwable t) {
                state.fail("执行异常: " + t);
            } finally {
                state.markEnded();
            }
        }

        /** Cooperative pause: wait while paused; true when the task was cancelled. */
        private boolean pauseAndCancelCheck() {
            synchronized (state.monitor) {
                while (state.paused && !state.cancelled) {
                    try {
                        state.monitor.wait();
                    } catch (final InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
                if (state.cancelled) {
                    return true;
                }
            }
            return false;
        }

        /** Backoff sleep interruptible by cancel/control; true when interrupted. */
        private boolean waitInterruptibly(final long millis) {
            synchronized (state.monitor) {
                if (state.cancelled) {
                    return true;
                }
                try {
                    state.monitor.wait(millis);
                    return state.cancelled;
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return true;
                }
            }
        }

        private boolean cancelledCheck() {
            synchronized (state.monitor) {
                return state.cancelled;
            }
        }

        private ChatModel resolveModel() {
            if (modelResolver == null) {
                return chatModel;
            }
            final Map<String, String> options = state.goal.options();
            final String model = options == null ? null : options.get(OPTION_MODEL);
            if (model == null || model.isBlank()) {
                return chatModel;
            }
            final ChatModel resolved = modelResolver.apply(model);
            if (resolved == null) {
                throw new IllegalStateException("模型解析器未返回模型: " + model);
            }
            return resolved;
        }

        /**
         * Context-budget check after each tool feedback round: when the history
         * exceeds {@link AgentRuntimeProperties#maxContextTokens()}, the prefix is
         * summarized into one system message and only the recent tail window stays
         * verbatim ({@link AgentRuntimeProperties#compressionKeepLast()}).
         * Compression failures degrade gracefully — the history stays as-is.
         */
        private void maybeCompress(final List<Message> messages, final ChatModel model) {
            final int budget = properties.maxContextTokens();
            final int keepLast = properties.compressionKeepLast();
            if (budget <= 0 || keepLast >= messages.size() || estimateTokens(messages) <= budget) {
                return;
            }
            final int compressCount = messages.size() - keepLast;
            final String summary;
            try {
                summary = summarize(model, messages.subList(0, compressCount));
            } catch (final Exception e) {
                journal.append(state.taskId, RuntimeEvent.Kind.STEP,
                        "上下文压缩失败（保留原消息继续）: " + e.getMessage());
                return;
            }
            final List<Message> kept = new ArrayList<>(messages.subList(compressCount, messages.size()));
            messages.clear();
            messages.add(new SystemMessage("【历史对话摘要】" + summary));
            messages.addAll(kept);
            journal.append(state.taskId, RuntimeEvent.Kind.STEP,
                    "上下文压缩: " + compressCount + " 条消息 → 摘要，保留最近 " + keepLast + " 条");
        }

        /** One summarization call: ask the same model to condense the history prefix. */
        private String summarize(final ChatModel model, final List<Message> toCompress) {
            final List<Message> summaryMessages = new ArrayList<>();
            summaryMessages.add(new SystemMessage("你是对话摘要器：把以下对话压缩为不超过 200 字的摘要，"
                    + "保留关键事实、已完成的决定与未完成事项，不要遗漏数字与专有名词。"));
            summaryMessages.addAll(toCompress);
            return model.call(new Prompt(summaryMessages)).getResult().getOutput().getText();
        }

        /** Rough token estimate (chars / 4): a budget knob, not a tokenizer replacement. */
        private static int estimateTokens(final List<Message> messages) {
            long chars = 0;
            for (final Message message : messages) {
                if (message instanceof ToolResponseMessage toolResponse) {
                    for (final ToolResponseMessage.ToolResponse response : toolResponse.getResponses()) {
                        final String data = response.responseData();
                        chars += data == null ? 0 : data.length();
                    }
                } else {
                    final String text = message.getText();
                    chars += text == null ? 0 : text.length();
                }
            }
            return (int) (chars / 4);
        }

        private UserMessage userMessage(final GoalSpec goal) {
            final String text = goal.goal() + (goal.context() == null || goal.context().isBlank()
                    ? "" : "\n\n【上下文（主题范围摘要）】\n" + goal.context());
            return new UserMessage(text);
        }

        private long backoffMs(final int attempt) {
            final long raw = (long) (properties.backoffInitialMs()
                    * Math.pow(properties.backoffMultiplier(), attempt - 1));
            return Math.min(raw, properties.backoffMaxMs());
        }

        private String summarize(final String arguments) {
            if (arguments == null || arguments.length() <= ARG_SUMMARY_MAX) {
                return arguments == null ? "" : arguments;
            }
            return arguments.substring(0, ARG_SUMMARY_MAX) + "...";
        }

        private String invoke(final ToolCallback callback, final AssistantMessage.ToolCall call) {
            if (callback == null) {
                return "未知工具: " + call.name();
            }
            try {
                return callback.call(call.arguments());
            } catch (final Exception e) {
                return "工具执行异常: " + e.getMessage();
            }
        }
    }

    /**
     * Build the request options with the task tools attached.
     *
     * <p>Provider models expect their concrete options type (e.g. OpenAI requires
     * {@code OpenAiChatOptions}); mutating the model's own defaults preserves it.
     * Fall back to a generic {@link ToolCallingChatOptions} for models without
     * provider options.
     */
    private static ChatOptions buildOptions(final ChatModel model, final List<ToolCallback> callbacks) {
        final ChatOptions base = model.getOptions();
        if (base instanceof ToolCallingChatOptions toolCalling) {
            return toolCalling.mutate().toolCallbacks(callbacks).build();
        }
        return ToolCallingChatOptions.builder().toolCallbacks(callbacks).build();
    }
}
