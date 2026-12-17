# JAgent

JAgent 是一个基于 [Spring AI](https://spring.io/projects/spring-ai) 的 Java Agent 脚手架，包含三部分：

1. **jagent-runtime** —— 轻量、通用的 Agent 运行时（自研编排：工具循环 / 状态机 / 事件流 / 退避重试 / 工作区），不绑定任何业务领域；
2. **jagent-examples** —— Spring AI 常见用法示例集（ChatClient、工具调用、多模型路由、结构化输出、离线 Mock 测试、运行时快速上手）；
3. **jagent-examples-mcp** —— MCP 示例集（server / client 直连、Nacos 服务发现、Nacos MCP Registry）。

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
| `jagent-examples` | 9 个可运行的 Spring AI 用法示例（见下） |
| `jagent-examples-mcp` | MCP 示例：server / client 直连、Nacos 服务发现、Nacos MCP Registry |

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
export OPENAI_API_KEY=your-api-key        # 你的 API 密钥
export OPENAI_BASE_URL=https://...        # 你的 OpenAI 兼容端点地址
export OPENAI_MODEL=...                   # 可选：模型名，默认 qwen3.7-plus
```

运行示例前设置上述环境变量指向你的 OpenAI 兼容端点（官方 API 或任意标准 OpenAI 协议的第三方网关均可）；配置中的内置默认值仅供仓库开发环境使用，使用你自己的端点时必须通过环境变量覆盖。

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
| `jagent.agent.max-context-tokens` | `0` | 上下文 token 预算（字符数/4 估算）；超限时将历史前缀压缩为摘要（`0` = 不启用） |
| `jagent.agent.compression-keep-last` | `4` | 压缩后保留原文的最近消息条数 |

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
# 真实模型示例需先设置 OPENAI_API_KEY / OPENAI_BASE_URL（见上文「连接模型」）；mock 示例无需密钥
```

| 示例 | 入口类 | 说明 |
| --- | --- | --- |
| 基础调用 | `com.jagent.examples.basic.ChatClientBasicExample` | ChatClient 阻塞调用与流式输出 |
| Function Calling 协议 | `com.jagent.examples.functioncalling.FunctionCallingExample` | 真实模型 + 天气工具跑通协议三步：声明工具→调用意图→回填结果 |
| 工具调用 | `com.jagent.examples.toolcalling.ToolCallingExample` | `@Tool` 注解 POJO 与手工 `MethodToolCallback` 两种注册方式；一次声明两个工具，模型自主选择 |
| 多模型路由 | `com.jagent.examples.multimodel.MultiModelRoutingExample` | planner / generator 双槽位 + 运行时 model 选项路由 |
| 结构化输出 | `com.jagent.examples.structured.StructuredOutputExample` | `entity(Class)` 反序列化 JSON 结果 |
| Mock 测试 | `com.jagent.examples.mock.MockTestingExample` | MockChatModel 离线验证工具循环（无需密钥） |
| 上下文压缩 | `com.jagent.examples.context.ContextCompressionExample` | 小 token 预算触发运行时对消息历史自动摘要压缩 |
| DAG 规划执行 | `com.jagent.examples.dag.DagPlanningExample` | 五节点 DAG（研究→大纲→两节并行→汇总），上游产出注入下游上下文，失败节点级联 SKIPPED |
| 运行时上手 | `com.jagent.examples.agent.AgentRuntimeQuickstartExample` | 真实模型 + AgentRuntime + 业务工具最小集成 |

运行示例（以工具调用为例）：

```bash
mvn spring-boot:run -pl jagent-examples \
  -Dspring-boot.run.main-class=com.jagent.examples.toolcalling.ToolCallingExample
```

## MCP 示例（jagent-examples-mcp）

MCP（Model Context Protocol）示例，演示把内部业务系统（模拟）暴露为 MCP 工具，并由客户端跨进程消费：

| 子模块 | 入口类 | 说明 |
| --- | --- | --- |
| `jagent-mcp-server` | `com.jagent.examples.mcp.server.McpServerExample` | `@McpTool` 暴露知识库搜索与员工通讯录工具，Streamable-HTTP 协议（`POST /mcp`），无模型依赖 |
| `jagent-mcp-client` | `com.jagent.examples.mcp.client.quickstart.McpClientQuickstartExample` | 最小闭环：启动时发现远端工具（tools/list），打印工具清单，由模型经 `ChatClient` 自主调用 MCP 工具回答问题 |
| `jagent-mcp-client` | `com.jagent.examples.mcp.client.McpClientExample` | 进阶：MCP 工具接入 Agent 运行时，经 `AgentRuntime.submit(goal, tools, externalCallbacks)` 由运行时工具循环驱动 |
| `jagent-mcp-nacos/jagent-mcp-nacos-server` | `com.jagent.examples.mcp.nacos.server.NacosMcpServerExample` | server 注册到 Nacos（随机端口，`spring.cloud.nacos.discovery`） |
| `jagent-mcp-nacos/jagent-mcp-nacos-client` | `com.jagent.examples.mcp.nacos.client.NacosMcpClientExample` | client 从 Nacos 按服务名发现实例、订阅变更，实例上下线自动建连 / 断连 |
| `jagent-mcp-registry/jagent-mcp-registry-server` | `com.jagent.examples.mcp.registry.server.NacosMcpRegistryServerExample` | server 启动时把实例地址和工具元数据（`toolSpec`）注册到 Nacos MCP Registry（需 Nacos 3.x 开启鉴权） |
| `jagent-mcp-registry/jagent-mcp-registry-client` | `com.jagent.examples.mcp.registry.client.JAgentMcpRegistryClientExample` | client 用 `spring-ai-alibaba-starter-mcp-distributed` 从 MCP Registry 读取工具列表并自动建连 |

运行前先设置 `OPENAI_API_KEY` / `OPENAI_BASE_URL`（见上文「连接模型」）。启动顺序不能反：MCP client 启动时会立刻向 server 发起 `initialize` 握手，因此必须先启动 server（终端 1）再运行 client（终端 2）；若 server 未启动，client 会以 `Client failed to initialize by explicit API call` 报错退出。`jagent-mcp-nacos` 与 `jagent-mcp-registry` 同理：先启动 Nacos（3.x，MCP Registry 场景需开启鉴权）和对应 server，再运行 client；registry client 在 server 未启动时会报 `[Nacos Mcp Sync Client] No McpSyncClient available`：

```bash
# 终端 1：MCP server（监听 8080）
mvn spring-boot:run -pl jagent-examples-mcp/jagent-mcp-server

# 终端 2：最小 client 示例（发现工具 → 模型调用 → 回答）
mvn spring-boot:run -pl jagent-examples-mcp/jagent-mcp-client \
  -Dspring-boot.run.main-class=com.jagent.examples.mcp.client.quickstart.McpClientQuickstartExample

# 或：Agent 运行时版 client
mvn spring-boot:run -pl jagent-examples-mcp/jagent-mcp-client
```

`jagent-mcp-client` 的集成测试（`McpClientIntegrationTest`）以固定测试端口内嵌启动 MCP server，并用脚本化模型验证 client → server → 工具调用全链路，无需密钥与外部进程，可直接进 CI。

## 构建

```bash
mvn test        # jagent-runtime 单测 + jagent-examples 编译
mvn install     # 安装到本地仓库，供其他项目依赖
```

## 许可证

[Apache License 2.0](LICENSE)
