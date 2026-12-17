# 跨进程的工具调用：MCP 协议、Spring AI 封装与代码示例

> 本文是 JAgent 系列的第三篇。前两篇讲了模型怎么「借手」干活（function calling 三步协议）和工具怎么「自我介绍」（注册方式与 Schema 设计）。那些场景里，工具和模型在同一个进程。本文把边界推远一步：**工具跑在另一个进程里，模型照样用**——这就是 MCP（Model Context Protocol）。
> 配套示例：[McpServerExample](https://github.com/mist-river/jagent/blob/main/jagent-examples-mcp/jagent-mcp-server/src/main/java/com/jagent/examples/mcp/server/McpServerExample.java) + [EnterpriseApiTools](https://github.com/mist-river/jagent/blob/main/jagent-examples-mcp/jagent-mcp-server/src/main/java/com/jagent/examples/mcp/server/EnterpriseApiTools.java)（server 侧）、[McpClientQuickstartExample](https://github.com/mist-river/jagent/blob/main/jagent-examples-mcp/jagent-mcp-client/src/main/java/com/jagent/examples/mcp/client/quickstart/McpClientQuickstartExample.java)（最小 client）。

## 一、MCP 是什么

MCP 是 Anthropic 在 2024 年底开源的一个协议，2025 年被各家模型厂商和工具平台广泛采纳。它解决的是一个工具集成问题。

没有 MCP 的时候，想给模型接一个外部工具（知识库搜索、项目管理、数据库查询），工具提供方得为每一家模型客户端各写一遍对接代码：OpenAI 的客户端一套，Anthropic 的一套，自建应用再一套。十个工具、五个客户端，就是五十份对接代码。MCP 把这件事标准化：**工具怎么被发现、怎么被描述、怎么被调用，统一成一套协议**。工具提供方实现一个 MCP server，任何 MCP client 都能消费它——一份实现，处处可用。

协议里有两个角色：

- **server**：提供能力的一方。它把工具（协议里还有 resources、prompts 两类能力，本文聚焦 tools）暴露出来，等待客户端查询和调用；
- **client**：消费能力的一方，通常内嵌在模型应用里。它连接 server，发现工具，在模型需要时发起调用。

下一节直接从协议报文看它怎么工作。

## 二、MCP 协议本身：用 curl 就能对话

MCP 的门槛比想象中低得多。它不是什么黑盒：**整个协议就是跑在 HTTP 上的 JSON-RPC 2.0**。你会发 HTTP 请求、读 JSON，就已经具备看懂它的全部前置知识。本节不引入任何框架，用一个 curl 把协议的核心对话完整走一遍。

### 2.1 骨架：JSON-RPC 2.0

协议里每一句话（一个消息）都长这样：

```json
{"jsonrpc": "2.0", "id": 1, "method": "tools/list", "params": {}}
```

- `jsonrpc`：协议版本，固定 2.0；
- `id`：请求编号，响应原样带回，用于把响应和请求对上号；
- `method`：要做什么。MCP 的「能力」就是一组 method 名：`initialize`、`tools/list`、`tools/call`、`resources/read`、`prompts/get`……；
- `params`：参数。不同的 method 有不同的参数结构。

响应只有两种形态：成功带 `result`，失败带 `error`（`code` + `message` + 可选的 `data`）。请求带有 `id`，还有一种**通知**（notification）没有 `id`——发出去不要回执，比如客户端初始化完成后发的 `notifications/initialized`。

### 2.2 initialize：握手与能力协商

客户端连上 server 的第一句话是 `initialize`，各自亮出身份和能力。实测报文（`POST /mcp`）：

```json
// 请求
{
  "jsonrpc": "2.0", "id": 1, "method": "initialize",
  "params": {
    "protocolVersion": "2025-06-18",
    "capabilities": {},
    "clientInfo": {"name": "curl-probe", "version": "1.0"}
  }
}

// 响应
{
  "jsonrpc": "2.0", "id": 1,
  "result": {
    "protocolVersion": "2025-06-18",
    "capabilities": {
      "completions": {},
      "logging": {},
      "prompts": {"listChanged": true},
      "resources": {"subscribe": false, "listChanged": true},
      "tools": {"listChanged": true}
    },
    "serverInfo": {"name": "jagent-mcp-server", "version": "1.0.0"}
  }
}
```

三个要点：

1. **协议版本协商**：双方各报 `protocolVersion`（2025-06-18 是当前修订版），不一致就降级或拒绝。这是协议的「语言版本」。
2. **能力声明**：`capabilities` 是 server 的自我介绍——「我提供 tools、prompts、resources，其中 tools 支持变更通知（`listChanged: true`）」。客户端据此决定能做什么、要不要订阅通知。
3. **身份**：`serverInfo` 里是 server 的 name/version。你会在日志、调试器里反复看到它。

初始化完成后，客户端应发一条 `notifications/initialized` 通知告知「我这边就绪了」——没有 `id`，不需要回执。

### 2.3 tools/list：工具的线上形态

握手之后，客户端向 server 要工具清单。这是「发现」动作的全部——一个请求，换回一份 JSON。实测报文：

```json
// 请求
{"jsonrpc": "2.0", "id": 2, "method": "tools/list", "params": {}}

// 响应（节选）
{
  "jsonrpc": "2.0", "id": 2,
  "result": {
    "tools": [
      {
        "name": "searchKnowledgeBase",
        "description": "搜索公司内部知识库，返回匹配的条目内容",
        "inputSchema": {
          "$schema": "https://json-schema.org/draft/2020-12/schema",
          "type": "object",
          "properties": {
            "query": {"type": "string", "description": "搜索关键词，例如「API 网关」"}
          },
          "required": ["query"]
        },
        "annotations": {
          "title": "",
          "readOnlyHint": false,
          "destructiveHint": true,
          "idempotentHint": false,
          "openWorldHint": true
        }
      }
    ]
  }
}
```

看到这份报文，第二篇的内容全部对上了：`name`、`description`、`inputSchema`——**线上传输的工具定义，就是第二篇的 `ToolDefinition` 三要素**。第二篇说「注册的本质是把三要素组装出来交给客户端序列化」，现在序列化的产物就在眼前。

额外多出来的是 `annotations`，协议 2025-06-18 版给工具的附加语义标注：

- `destructiveHint: true`：调用可能产生破坏性副作用（写库、删数据），客户端/用户界面可以据此弹确认；
- `idempotentHint: false`：重复调用结果可能不同；
- `readOnlyHint: false`：调用会改变状态，不是只读的；
- `openWorldHint: true`：工具与外部世界交互。

这些 hint 是给**调度方**的提示，不是给模型的。模型看 `description` 和 `inputSchema`，调度方（你的代码）看 `annotations` 决定策略——比如对 `destructiveHint` 的工具加人工确认环节。

### 2.4 tools/call：调用与统一内容模型

拿到清单后，客户端让工具干活的方式就一句话——把工具名和参数发过去。实测报文：

```json
// 请求
{
  "jsonrpc": "2.0", "id": 3, "method": "tools/call",
  "params": {
    "name": "searchKnowledgeBase",
    "arguments": {"query": "API 网关"}
  }
}

// 响应
{
  "jsonrpc": "2.0", "id": 3,
  "result": {
    "content": [
      {"type": "text", "text": "【api 网关】公司 API 网关（gateway.internal）负责统一鉴权、限流与路由；接入需在网关后台申请应用，并选择订阅的 API 列表。"}
    ],
    "isError": false
  }
}
```

注意响应结构：`result.content` 是**数组**，元素是统一的内容块（content block）。现在只有 `{"type": "text", ...}`，协议还定义了 image、resource 等类型——工具返回值不是「一个字符串」，而是「一组内容块」。这个设计让 MCP 工具可以返回富内容，也让协议本身与「工具到底返回什么」解耦。

`isError: false` 表示工具执行成功。工具自己失败时应该返回 `isError: true` 并附错误文本——这是**业务错误**。另一种是**协议错误**：工具根本不存在，实测：

```json
{"jsonrpc": "2.0", "id": 4,
 "error": {"code": -32602, "message": "Unknown tool: invalid_tool_name", "data": "Tool not found: noSuchTool"}}
```

`-32602` 是 JSON-RPC 标准错误码（Invalid params），与业务错误彻底分开：业务错误是工具执行的结果，协议错误是对话本身出了问题。客户端据此能区分「工具坏了」和「工具不存在」。

### 2.5 传输方式：报文怎么传

上面所有报文都发到同一个 URL（`POST /mcp`），这是 Streamable HTTP 传输方式。细节都在 HTTP 层：

- 响应头里的 `Mcp-Session-Id` 标识会话，后续请求带上它，server 知道你是同一个人。同一个 URL、无状态 HTTP——每次 POST 都是独立请求，会话状态靠这个头维系；
- 客户端请求头 `Accept: application/json, text/event-stream`：普通响应是 JSON；需要流式（进度、日志）时，server 把这一次响应切到 SSE 格式——实测的 tools/list 响应就带 SSE 前缀（`id:...`、`event:message`、`data:` 行），表示「这段对话可能还有下文」；
- 除 Streamable HTTP 外，协议还定义了 stdio（子进程标准输入输出，本地工具场景）。2025-06-18 版废弃的是更早的 HTTP+SSE 传输方式（GET /sse 长连接加单独 POST 端点、请求响应两条通道的设计），由 Streamable HTTP 取代——SSE 本身没有消失，它作为流式响应格式继续在 Streamable HTTP 里用，两者不是并列关系。

总结第二节：**MCP = JSON-RPC 2.0 + 一组固定 method + 一种传输方式**。没有魔法。下面看 Spring AI 怎么把这些手工活自动化。

## 三、Spring AI 的封装：把协议藏进自动装配

第二节里 curl 手工做的事——握手、要清单、发调用、维护会话头——在 Spring AI 里全部由 starter 自动完成。分层是这样的：

```
你的代码（@McpTool 注解、properties 配置、注入 Provider）
        │
        ▼
Spring AI 封装层（spring-ai-starter-mcp-* / spring-ai-mcp）
   · 注解扫描 @McpTool → 生成 Tool + callHandler
   · 自动装配：读 properties → 建传输通道 → 建 McpClient/McpServer
   · 桥接：MCP 工具 → ToolCallback，与 Spring AI 工具框架统一
   · 变更通知 → Spring 事件（McpToolsChangedEvent）
        │
        ▼
MCP 官方 SDK（io.modelcontextprotocol，Java 版协议实现）
   · JSON-RPC 编解码、initialize 握手、tools/list、tools/call
   · Streamable HTTP / stdio 等传输方式
        │
        ▼
协议本身（第二节的报文）
```

### 3.1 server 侧封装

Server 进程里，框架做了三件事，对应第二节的三个环节：

1. **注解扫描注册**：容器里所有带 `@McpTool` 的 Bean 方法被扫描出来，每个方法生成一条 `SyncToolSpecification`——`McpSchema.Tool`（就是 2.3 节报文里的 name/description/inputSchema/annotations）+ `callHandler`（请求来了怎么调这个 Java 方法）；
2. **McpServer 组装**：这些 specification 注册进 `McpServer`（内存中的工具注册表，负责 `tools/list` 查询与 `tools/call` 路由）；
3. **挂载传输层**：WebMvc 传输层把 McpServer 挂到 `POST /mcp` 端点，处理会话头、JSON 编解码、SSE 输出——第二节里 curl 手工面对的一切。

### 3.2 client 侧封装

Client 进程里的封装可以概括为「**properties 声明连接，自动装配完成发现**」：

1. 配置文件里声明一个连接（一个连接 = 一个 McpSyncClient，可以声明多个，连多个 server）：
   ```properties
   spring.ai.mcp.client.streamable-http.connections.enterprise.url=http://localhost:8080
   ```
2. 启动时框架为每个连接建传输通道、发起 `initialize` 握手（2.2 节的报文）；
3. 所有 `McpSyncClient` 汇入 `SyncMcpToolCallbackProvider`；
4. 首次调用 `getToolCallbacks()` 时，对每个连接发 `tools/list`（2.3 节的报文），把响应里的每个工具包装成 `ToolCallback`——工具名默认保持原样（实测清单里就是 `getEmployeeContact`、`searchKnowledgeBase`）；出现重名时，默认的 `DefaultMcpToolNamePrefixGenerator` 给重复的那个加 `alt_1_` 这样的前缀。

### 3.3 桥接的意义：ToolCallback 同构

第 4 步是 Spring AI 封装里最重要的一步。回忆第二篇的结论：两条注册路线殊途同归，产物都是 `ToolCallback`。**MCP 远端工具包装出来的，还是 `ToolCallback`**。于是：

- `ChatClient.tools(...)` 用它——本地工具、远端工具混着传，模型无感。

模型看到的 tools JSON 完全一样（第二篇的三要素），差异只在调用落地时：本地工具同进程反射，MCP 工具序列化成 `tools/call` 走 HTTP。**工具的实现位置变了，消费方式完全不变**——这是 MCP 作为协议的价值，也是 Spring AI 封装的价值。

还有一个细节值得注意：`SyncMcpToolCallbackProvider` 实现了 `ApplicationListener<McpToolsChangedEvent>`。配合 2.2 节响应里的 `tools.listChanged: true`，server 运行时增删工具会推送通知，client 收到后刷新缓存。也就是说「发现」不是启动时的一次性动作，协议原生支持动态发现——Spring AI 把它转成了 Spring 事件。这是进阶话题，本文点到为止。

## 四、结合代码示例

配套示例分两个模块，server 侧代码极少、client 侧代码也不多——因为Spring AI的封装已经帮我们完成了大量工作。

### 4.1 server：唯一的业务代码是工具本身

[McpServerExample](https://github.com/mist-river/jagent/blob/main/jagent-examples-mcp/jagent-mcp-server/src/main/java/com/jagent/examples/mcp/server/McpServerExample.java) 只有 20 来行，就是一个空壳启动类：

```java
@SpringBootApplication
public class McpServerExample {
    public static void main(final String[] args) {
        SpringApplication.run(McpServerExample.class, args);
    }
}
```

没有手写任何协议代码——注解扫描、注册表、HTTP 端点全是自动装配。真正要写的是工具本身，[EnterpriseApiTools](https://github.com/mist-river/jagent/blob/main/jagent-examples-mcp/jagent-mcp-server/src/main/java/com/jagent/examples/mcp/server/EnterpriseApiTools.java) 里的两个方法：

```java
@McpTool(name = "searchKnowledgeBase", description = "搜索公司内部知识库，返回匹配的条目内容")
public String searchKnowledgeBase(
        @McpToolParam(description = "搜索关键词，例如「API 网关」", required = true) final String query) {
    ...
}
```

对照 2.3 节的实测报文：注解的 `name`/`description` 原样进入 `tools/list` 响应，`@McpToolParam` 的描述进入了 `inputSchema.properties.query.description`。**`@McpTool` 与第二篇的 `@Tool` 是同一套「声明式注册」思想的跨进程版本**——Schema 由签名自动生成，参数语义靠注解补。配套的 server 配置只有三行：同步工具类型（SYNC）、Streamable HTTP 传输方式、server 名（正是 2.2 节响应里 `serverInfo.name` 的来源）。

### 4.2 quickstart client：发现清单 + 模型直连

[McpClientQuickstartExample](https://github.com/mist-river/jagent/blob/main/jagent-examples-mcp/jagent-mcp-client/src/main/java/com/jagent/examples/mcp/client/quickstart/McpClientQuickstartExample.java) 是最小闭环——没有 Agent 运行时，只有三件事：

```java
// 1) 发现：getToolCallbacks() 触发 tools/list，打印拉到的工具清单
final ToolCallback[] callbacks = mcpTools.getToolCallbacks();
System.out.println("== 发现的 MCP 工具（" + callbacks.length + " 个） ==");
for (final ToolCallback callback : callbacks) {
    System.out.println("  " + callback.getToolDefinition().name()
            + " - " + callback.getToolDefinition().description());
}

// 2) 消费：把远端工具交给 ChatClient，模型自主调用
final String answer = ChatClient.builder(chatModel).build()
        .prompt("请调用 searchKnowledgeBase 工具查询「API 网关」，然后用一句话告诉我结果。")
        .tools((Object[]) callbacks)
        .call().content();
```

第一步打印出的清单，就是 2.3 节 `tools/list` 报文。实测运行输出：

```
== 发现的 MCP 工具（2 个） ==
  getEmployeeContact - 查询员工联系方式与所属部门
  searchKnowledgeBase - 搜索公司内部知识库，返回匹配的条目内容
== 回答 ==
公司 API 网关（gateway.internal）负责统一鉴权、限流与路由，接入需在网关后台申请应用并选择订阅的 API 列表。
```

注意：`callbacks` 来自 MCP 连接，但 `ChatClient.tools(...)` 的用法与第二篇传本地工具时**完全一样**。这就是 3.3 节「ToolCallback 同构」在代码里的体现。

### 4.3 一次问答的完整链路

把第二、四节串起来，quickstart 那次回答背后发生了这些事：

```
Client                 llm(模型)                Server
  │  ① prompt + 2 个工具 schema（来自 tools/list）        │
  │──────────────────────►│                            │
  │  ② tool_calls: searchKnowledgeBase {query:"API 网关"}│
  │◄──────────────────────│                            │
  │  ③ 目标是 MCP 工具 → POST /mcp 发 tools/call（2.4 节报文）│
  │────────────────────────────────────────────────────►│
  │                    ④ 查注册表 → 反射调用 searchKnowledgeBase
  │  ⑤ CallToolResult（content 数组 + isError:false）    │
  │◄────────────────────────────────────────────────────│
  │  ⑥ 转成 ToolResponse 回填，再请求模型                  │
  │──────────────────────►│                            │
  │  ⑦ 最终回答                                          │
  │◄──────────────────────│                            │
```

第 ①③⑤ 步与第一篇文章 function calling 的三步协议完全同构——**模型无状态、循环由客户端驱动、结果回填重放**——唯一的变化是「执行工具」从同进程方法调用换成了 `tools/call` 报文。第一篇文章的两个架构问题（`tool_call_id` 为什么存在、模型为什么「记得」上一轮）在这里的答案一模一样：回填的消息里带着 `tool_call_id`，模型从重放的上下文里获取信息。

## 五、小结

- MCP 要解决的集成成本问题：工具与模型之间统一协议，server 实现一次、所有 client 通用；
- MCP 协议 = JSON-RPC 2.0 + 一组固定 method（`initialize`、`tools/list`、`tools/call`）+ 一种传输方式（Streamable HTTP / stdio），用 curl 就能对话；
- `initialize` 握手：双方协商协议版本，server 亮出能力声明；
- `tools/list` 返回工具清单，每个工具就是「三要素 + annotations」；
- `tools/call` 执行工具，结果用统一内容模型返回（content block 数组 + isError 标记）；
- 协议错误（JSON-RPC error code）与业务错误（`isError: true`）是两套体系，客户端要分开处理；
- Spring AI 的封装分两层：官方 SDK 实现协议细节，Spring AI 实现注解扫描、自动装配与 ToolCallback 桥接；桥接之后，MCP 工具与本地工具在 `ChatClient` 面前完全同构；
- 配套示例的最小闭环：server 写 `@McpTool` 工具，client 注入 Provider 拿 `ToolCallback[]`，其余全部自动装配。

下一篇把写死在配置里的 server 地址换成注册中心：服务发现、订阅刷新，实例上下线时 client 自动建连或断连，不用重启。
