# JAgent

JAgent 是一个基于 [Spring AI](https://spring.io/projects/spring-ai) 的 Java Agent 脚手架，包含两部分：

1. **jagent-runtime** —— 轻量、通用的 Agent 运行时（自研编排：工具循环 / 状态机 / 事件流 / 退避重试 / 工作区），不绑定任何业务领域；
2. **jagent-examples** —— Spring AI 常见用法示例集（ChatClient、工具调用、多模型路由、结构化输出、离线 Mock 测试、运行时快速上手）。

运行时定位是**通用的**：任何想在自己的 Java 应用中接入 LLM Agent 能力的项目，都可以把 jagent-runtime 作为依赖，通过「目标（Goal）+ 工具（RuntimeTool）」把业务能力交给 Agent 编排，业务侧无需关心模型协议与工具循环细节。

## 设计原则

- **Spring AI 只做客户端**：模型接入、协议适配、自动装配由 Spring AI 提供；工具循环、状态机、事件、重试退避全部由 JAgent 自研实现（Spring AI 2.x 已不提供模型内部工具循环，JAgent 的运行时是工具的唯一执行点，mock 与真实模型行为一致）；
- **工具通用化**：工具以 `RuntimeTool` 接口 + `@ToolSpec` 元数据声明，运行时通过反射自动映射为模型工具，不硬编码任何业务工具；
- **单会话循环**：一次任务提交 = 一个会话，循环「调用模型 → 执行工具 → 回填结果」，受迭代上限与任务超时约束；
- **协作式控制**：`PAUSE` / `RESUME` / `CANCEL` 三态控制，取消会打断退避等待，快速收敛到终态；
- **可恢复**：任务进度与草稿按任务 ID 落盘到工作区目录，支持事后恢复；
- **模型路由**：目标选项中的 `model` 键经 `Function<String, ChatModel>` 解析，业务可声明多槽位（如 planner / generator）。

## 模块

| 模块 | 说明 |
| --- | --- |
| `jagent-runtime` | AgentRuntime SPI + 自研编排实现 + MockChatModel + Spring Boot 自动装配 |
| `jagent-examples` | 6 个可运行的 Spring AI 用法示例（见下） |

## 快速开始

### 环境要求

- JDK 21+
- Maven 3.9+

### 引入依赖

```xml
<dependency>
    <groupId>com.jagent</groupId>
    <artifactId>jagent-runtime</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

### 连接模型

JAgent 通过 Spring AI 的 OpenAI 兼容客户端接入任意 OpenAI 兼容端点（官方 API 或第三方网关均可），由环境变量驱动，代码与配置中不包含任何供应商特定信息：

```bash
export OPENAI_API_KEY=your-api-key        # 必填，任意 OpenAI 兼容服务的密钥
export OPENAI_BASE_URL=https://...        # 可选，自定义端点；不设则走官方 API
```

`jagent-runtime` 的自动装配会在容器中存在 `ChatModel` Bean 时自动装配 `AgentRuntime`（`type=simple`），无需额外配置。

### 运行时配置（`jagent.agent.*`）

| 配置项 | 默认值 | 说明 |
| --- | --- | --- |
| `jagent.agent.max-iterations` | `200` | 单次任务工具循环的最大迭代轮数 |
| `jagent.agent.retries` | `3` | 模型调用异常后的最大重试次数 |
| `jagent.agent.backoff-initial-ms` | `15000` | 退避起始间隔（毫秒） |
| `jagent.agent.backoff-multiplier` | `2.0` | 退避倍数（指数退避） |
| `jagent.agent.backoff-max-ms` | `60000` | 退避间隔上限（毫秒） |
| `jagent.agent.task-timeout-seconds` | `3600` | 单次任务的超时时间（秒） |
| `jagent.agent.workspace-dir` | `data/agent-workspaces` | 任务工作区目录（进度与草稿落盘） |

## 核心契约

```java
// 任务目标：goal = 任务描述；context = 主题范围摘要（正文由工具按需获取，控制上下文长度）
GoalSpec goal = new GoalSpec("生成 xxx 的说明文档", "主题摘要…", Map.of("model", "generator"));

// 运行时入口
AgentRuntime runtime = ...;                      // 自动装配或手动 new SimpleAgentRuntime(...)
RuntimeTask task = runtime.submit(goal, List.of(toolA, toolB));  // 异步执行
List<RuntimeEvent> events = runtime.events(task.taskId());       // 事件增量拉取
runtime.control(task.taskId(), RuntimeControl.PAUSE);            // 暂停 / RESUME / CANCEL
```

### 声明业务工具

工具是 `RuntimeTool` 接口 + `@ToolSpec` 注解（接口方法编译需启用 `-parameters`）：

```java
public interface MyTool extends RuntimeTool {

    @ToolSpec(description = "查询今天天气", inputSchema = """
            {"type":"object","properties":{"city":{"type":"string","description":"城市名"}},"required":["city"]}""")
    String weather(String city);
}
```

实现类注入运行时后，`ToolCallbackAdapter` 自动扫描接口方法并映射为模型可调用的工具；`@ToolSpec.inputSchema` 为 JSON Schema 字符串（必填）。

### Mock 模型（离线空跑）

`jagent-runtime` 自带 `MockChatModel`：以脚本化 `Responder` 函数返回确定性响应（含工具调用轮），全程无网络依赖，供单测与离线冒烟使用。业务侧只需定义自己的 `ChatModel` Bean 即可替换真实模型。

## 示例（jagent-examples）

每个示例都带独立 `main` 方法，用 Maven 运行：

```bash
cd jagent-examples
export OPENAI_API_KEY=...      # mock 示例无需真实密钥
```

| 示例 | 入口类 | 说明 |
| --- | --- | --- |
| 基础调用 | `com.jagent.examples.basic.ChatClientBasicExample` | ChatClient 阻塞调用与流式输出 |
| 工具调用 | `com.jagent.examples.toolcalling.ToolCallingExample` | `@Tool` 注解 POJO 与手工 `MethodToolCallback` 两种注册方式 |
| 多模型路由 | `com.jagent.examples.multimodel.MultiModelRoutingExample` | planner / generator 双槽位 + 运行时 model 选项路由 |
| 结构化输出 | `com.jagent.examples.structured.StructuredOutputExample` | `entity(Class)` 反序列化 JSON 结果 |
| Mock 测试 | `com.jagent.examples.mock.MockTestingExample` | MockChatModel 离线验证工具循环（无需密钥） |
| 运行时上手 | `com.jagent.examples.agent.AgentRuntimeQuickstartExample` | 真实模型 + AgentRuntime + 业务工具最小集成 |

运行示例（以工具调用为例）：

```bash
mvn spring-boot:run -pl jagent-examples \
  -Dspring-boot.run.main-class=com.jagent.examples.toolcalling.ToolCallingExample
```

## 构建

```bash
mvn test        # jagent-runtime 单测 + jagent-examples 编译
mvn install     # 安装到本地仓库，供其他项目依赖
```

## 许可证

[Apache License 2.0](LICENSE)
