# 把工具清单交给注册中心：Nacos MCP Registry 实践

> 本文是 JAgent 系列的第五篇。第四篇把 MCP server 的实例地址注册到 Nacos，解决了 client 去哪连的问题，但工具列表还是要连上 server 之后通过 `tools/list` 查询。本文介绍 Nacos 3.x 的 MCP Registry：server 注册时把工具元数据（名称、描述、入参 JSON Schema）一并写入 Nacos，client 从注册中心读取工具列表。
> 配套示例：[server](https://github.com/mist-river/jagent/blob/main/jagent-examples-mcp/jagent-mcp-registry/jagent-mcp-registry-server/src/main/java/com/jagent/examples/mcp/registry/server/NacosMcpRegistryServerExample.java)、[client](https://github.com/mist-river/jagent/blob/main/jagent-examples-mcp/jagent-mcp-registry/jagent-mcp-registry-client/src/main/java/com/jagent/examples/mcp/registry/client/JAgentMcpRegistryClientExample.java)。文中所有日志均为实际运行输出。

## 一、第四篇之后还缺什么

第四篇注册到 Nacos 的数据是「服务名 -> 实例列表」，和 Eureka、Consul 这类注册中心存的东西一样。client 的流程是：查实例地址 -> 连接 server -> 调用 `tools/list` 获取工具列表。

这个流程有两个不便的地方：

- 想知道系统里有哪些 MCP 服务、各提供什么工具，必须先连上对应的 server；
- 工具清单依赖连接，只能知道已经连上的 server 有什么工具。

Nacos 3.x 提供了 MCP Registry，注册的对象从实例地址扩展为 MCP server 的完整元数据：协议、版本、能力、工具清单、后端实例。和第四篇对比如下：

| 对比项 | 第四篇：普通服务注册 | 第五篇：MCP Registry |
| --- | --- | --- |
| 注册内容 | 实例地址（ip:port） | server 元数据：协议、版本、能力、工具清单、后端实例 |
| 控制台查看 | 服务列表 | MCP 列表（可查看 toolSpec） |
| client 获取工具 | 连接 server 后调用 `tools/list` | 从注册中心读取 |

整体流程：

```
MCP server 实例 ──注册(实例 + toolSpec)──► Nacos MCP Registry
                                              ▲
MCP client ──按服务名拉元数据，自动建连──────┘
```

这里注意一下：变的只是工具列表的来源。以前是通过 `tools/list` 从 server 查询，现在由 server 在注册时上报、client 从注册中心读取。调用工具时 client 仍然要连接 server，调用链路没有变化。

## 二、server 侧：注册实例和工具元数据

示例模块 `jagent-mcp-registry-server` 的代码和第三篇、第四篇一样，启动类是空壳，`EnterpriseApiTools` 里的 `@McpTool` 工具没有改动。改动只有依赖和配置。

### 2.1、依赖

```xml
<dependency>
    <groupId>com.alibaba.cloud.ai</groupId>
    <artifactId>spring-ai-alibaba-starter-mcp-registry</artifactId>
    <version>2.1.0.1</version>
</dependency>
```

2.1.0.1 对应 Spring AI 2.1.0 和 Spring Boot 4.2.0，和项目版本一致。

### 2.2、配置

```properties
spring.ai.mcp.server.name=jagent-mcp-registry-server
spring.ai.mcp.server.type=SYNC
spring.ai.mcp.server.protocol=STREAMABLE

spring.ai.alibaba.mcp.nacos.server-addr=127.0.0.1:8848
spring.ai.alibaba.mcp.nacos.username=nacos
spring.ai.alibaba.mcp.nacos.password=jagent-nacos-2026
spring.ai.alibaba.mcp.nacos.register.enabled=true
spring.ai.alibaba.mcp.nacos.register.service-name=jagent-mcp-registry-server
```

`register.enabled=true` 必须配置。注册自动配置类的条件注解是 `@ConditionalOnProperty(prefix="spring.ai.alibaba.mcp.nacos.register", name="enabled", matchIfMissing=false)`，默认关闭。

### 2.3、启动日志

```
c.a.c.ai.mcp.register.NacosMcpRegister   : Mcp server type: mcp-streamable
c.a.c.ai.mcp.register.NacosMcpRegister   : [Nacos MCP Register] Checking compatible for mcp server
com.alibaba.nacos.client.naming          : [REGISTER-SERVICE] public registering service
    jagent-mcp-registry-server with instance Instance{instanceId='null', ip='192.168.139.152', port=61768, ...}
c.a.c.ai.mcp.register.NacosMcpRegister   : [Nacos MCP Register] Register mcp server endpoint
    to nacos successfully
```

### 2.4、注册流程

注册由 `NacosMcpRegister` 完成，流程如下：

1. 监听 `WebServerInitializedEvent`，Web 端口就绪后触发；
2. 从 `McpAsyncServer` 取出已注册的工具列表；
3. 使用 `JsonSchemaUtil` 把每个工具的入参转成 JSON Schema；
4. 调用 Nacos 管理接口 `/nacos/v3/admin/ai/mcp` 写入元数据；
5. 把实例地址注册到 naming 服务，作为 backend endpoint。

### 2.5、注册后的元数据

调用 `/v3/admin/ai/mcp` 详情接口的实际返回（节选）：

```json
{
  "name": "jagent-mcp-registry-server",
  "protocol": "mcp-streamable",
  "versionDetail": { "version": "1.0.0", "is_latest": true },
  "backendEndpoints": [
    { "address": "192.168.139.152", "port": 61768, "path": "/mcp" }
  ],
  "toolSpec": {
    "tools": [
      {
        "name": "getEmployeeContact",
        "description": "查询员工联系方式与所属部门",
        "inputSchema": {
          "type": "object",
          "properties": { "name": { "type": "string", "description": "员工姓名" } },
          "required": ["name"]
        }
      },
      {
        "name": "searchKnowledgeBase",
        "description": "搜索公司内部知识库，返回匹配的条目内容",
        "inputSchema": {
          "type": "object",
          "properties": { "query": { "type": "string", "description": "搜索关键词，例如「API 网关」" } },
          "required": ["query"]
        }
      }
    ]
  }
}
```

对比第四篇注册的实例地址，这里多了 `toolSpec`，包含工具名、描述、参数类型和必填项。

## 三、Nacos 3.x 鉴权问题

MCP Registry 的管理接口有鉴权要求，Nacos 的启动方式需要调整。第四篇为了方便看日志是关闭鉴权（`NACOS_AUTH_ENABLE=false`）跑的，直接拿过来用会注册失败。

### 3.1、现象

```
[Nacos MCP Register] Failed to register mcp server to nacos
ErrCode:403, ErrMsg:{"status":403,"error":"Forbidden",
  "message":"Code: 401, Message: User not found! Please check user exist or password is right!.",
  "path":"/nacos/v3/admin/ai/mcp"}
```

原因有两点：

- MCP Registry 管理接口 `/nacos/v3/admin/ai/mcp` 即使 Nacos 关闭鉴权，也会校验身份，返回 `User not found`；
- 关闭鉴权时 auth 模块不会加载，登录接口不存在，请求 `POST /nacos/v3/auth/user/login` 返回 `No static resource`。

所以只能开启鉴权。

### 3.2、开启鉴权并初始化管理员

Nacos 3.x 已弃用默认的 nacos/nacos 弱密码，直接登录返回 `403 Access Denied`。需要先初始化管理员：

```bash
# 初始化管理员，服务端返回一次性随机密码
POST /nacos/v3/auth/user/admin        → {"data":{"username":"nacos","password":"Y#NdlrG0"}}

# 之后可以改成固定密码（示例用的就是改完后的密码）
PUT /nacos/v3/auth/user?username=nacos&newPassword=jagent-nacos-2026
```

配置里填好账号密码重启，注册成功。另外注意 API 端口是 8848，8080 只是控制台端口。

### 3.3、注册失败不影响启动

注册失败时 server 不会启动失败。`NacosMcpRegister` 在构造器里捕获异常，打印一条 ERROR 日志，MCP 服务本身照常运行，只是注册中心里没有这条记录。

## 四、client 侧：从注册中心获取工具

### 4.1、依赖和配置

```xml
<dependency>
    <groupId>com.alibaba.cloud.ai</groupId>
    <artifactId>spring-ai-alibaba-starter-mcp-distributed</artifactId>
    <version>2.1.0.1</version>
</dependency>
```

另外需要显式加 `spring-ai-mcp-annotations` 依赖。Spring AI 的 MCP 客户端自动配置在反射时引用了 `ClientMcpAsyncHandlersRegistry`，distributed starter 没有传递引入，缺少时启动报 `NoClassDefFoundError`。

```properties
# Nacos 连接（key = enterprise）
spring.ai.alibaba.mcp.nacos.client.enabled=true
spring.ai.mcp.client.type=SYNC
spring.ai.alibaba.mcp.nacos.client.configs.enterprise.server-addr=127.0.0.1:8848
spring.ai.alibaba.mcp.nacos.client.configs.enterprise.username=nacos
spring.ai.alibaba.mcp.nacos.client.configs.enterprise.password=jagent-nacos-2026

# 要消费的 server（key = enterprise，与上面一致）
spring.ai.alibaba.mcp.nacos.client.streamable.connections.enterprise.service-name=jagent-mcp-registry-server
spring.ai.alibaba.mcp.nacos.client.streamable.connections.enterprise.version=1.0.0
```

配置说明：

- `spring.ai.alibaba.mcp.nacos.client.enabled=true`：client 自动配置的类级开关，默认关闭，不配置不会生效；
- `configs.<key>` 和 `connections.<key>` 的 key 要保持一致，自动配置会用 connection 的 key 去 `nacosMcpOperationServiceMap` 里查找对应的 Nacos 连接；
- `version` 必须配置，对应 server 注册时的版本号，不配置会报 `version cannot be null`；
- `spring.ai.mcp.client.type=SYNC` 需要显式配置：`NacosMcpStreamableClientAutoConfiguration` 里 SYNC 和 ASYNC 两个 client bean 的条件注解都是 `matchIfMissing=true`，不配置 type 时两个都会创建，ASYNC 那个找不到 `McpAsyncClientConfigurer`，启动会报错。

### 4.2、示例代码

应用代码只做两件事：打印工具列表、让模型调用一次工具。

```java
final ToolCallback[] callbacks = toolCallbackProvider.getToolCallbacks();
// ... 打印工具名称和描述
final String answer = ChatClient.builder(chatModel).build()
        .prompt("请调用 searchKnowledgeBase 工具查询「API 网关」，然后用一句话告诉我结果。")
        .tools(toolCallbackProvider)
        .call().content();
```

### 4.3、和第四篇的实现对比

第四篇的 `NacosMcpConnectionRegistry` 做了四件事：发现实例、建立连接、订阅刷新、汇总工具。第五篇这四件事都由 starter 的自动配置完成。

| 职责 | 第四篇（手写注册表） | 第五篇（mcp-distributed） |
| --- | --- | --- |
| 发现 | `namingService.selectInstances(serviceName, true)` | starter 按服务名和版本查询 MCP Registry |
| 建连 | 手动 `McpClient.sync(transport).build()` | `StreamWebFluxDistributedSyncMcpClient.init()` |
| 订阅 | `namingService.subscribe(...)` 加全量对账 | `subscribe()` 监听 MCP Registry 变更 |
| 工具汇总 | `SyncMcpToolCallbackProvider.syncToolCallbacks(clients)` | `DistributedSyncMcpToolCallbackProvider` |
| 应用代码量 | 注册表加配置类约 200 行 | 示例类约 60 行，框架代码 0 行 |

### 4.4、starter 的自动配置类

`mcp-distributed` starter 的自动配置共 4 个类：

- `NacosMcpAutoConfiguration`：绑定 `spring.ai.alibaba.mcp.nacos.client.configs.*`，按 key 创建 Nacos 操作服务，组成 `nacosMcpOperationServiceMap`；
- `NacosMcpSseClientAutoConfiguration`：创建 SSE 类型的 distributed client（本篇未使用）；
- `NacosMcpStreamableClientAutoConfiguration`：创建 streamable 类型的 distributed client，按 connection 的 key 从上面的 map 取 Nacos 连接；
- `NacosMcpToolCallbackAutoConfiguration`：注册 `distributedSyncToolCallback`（SYNC 类型），把 distributed client 的工具汇总成 `ToolCallbackProvider`。

## 五、运行验证

运行顺序：Nacos（开启鉴权）-> server -> client。

client 日志（节选）：

```
StreamWebFluxDistributedSyncMcpClient : Added McpSyncClient: spring-ai-mcp-client
    - jagent-mcp-registry-server-192.168.139.152@@61768@@/mcp
StreamWebFluxDistributedSyncMcpClient : [Nacos Mcp Sync Client] McpSyncClient init,
    serverName: jagent-mcp-registry-server, version: 1.0.0, endpoint: NacosMcpServerEndpoint@...
StreamWebFluxDistributedSyncMcpClient : [Nacos Mcp Sync Client] Subscribe Mcp Server from nacos,
    serverName: jagent-mcp-registry-server, version: 1.0.0
从 Nacos MCP 注册中心发现并汇总的工具（2 个）：
  j_m_r_s_getEmployeeContact - 查询员工联系方式与所属部门
  j_m_r_s_searchKnowledgeBase - 搜索公司内部知识库，返回匹配的条目内容
模型回答：公司 API 网关（gateway.internal）负责统一鉴权、限流与路由，接入时需在网关后台申请应用并选择订阅的 API 列表。
```

client 配置里只有服务名和版本号 `jagent-mcp-registry-server@1.0.0`，日志里没有实例地址。从注册中心查到 endpoint（`init`）、订阅变更（`subscribe`）、获取 2 个工具、模型调用工具，整条链路由 starter 自动完成。

工具名前缀 `j_m_r_s_` 是官方工具汇总回调的拼接规则（取 server 名各段首字母），多个 server 有同名工具时不会冲突。

## 六、小结

- 第四篇的 naming 注册存实例地址，第五篇的 MCP Registry 存 server 元数据，包括工具清单的 JSON Schema；
- 工具列表的来源从 `tools/list` 变为注册时上报、从注册中心读取，调用工具时仍然要连接 server；
- server 侧需要 `register.enabled=true`；client 侧需要 `client.enabled=true`、`type=SYNC`，以及一致的 `configs`/`connections` key；
- Nacos 3.x 的 MCP Registry 要求鉴权，且默认弱密码已弃用，需要先初始化管理员；
- 依赖版本用 `spring-ai-alibaba 2.1.0.1`，和 Spring AI 2.1.0、Boot 4.2.0 对齐，不需要额外的兼容代码。

下一篇介绍消费端的另一种方式：Nacos MCP Router。client 不直连 server，只连接一个统一入口，由 Router 负责搜索、挂载和代理调用。
