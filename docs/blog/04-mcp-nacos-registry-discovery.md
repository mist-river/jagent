# 服务去哪找：MCP 服务注册与发现的 Nacos 方案

> 本文是 JAgent 系列的第四篇。第三篇讲完 MCP 协议与 Spring AI 的封装，留了一个尾巴：client 的配置里写死了 server 地址。本文把写死的地址换成注册中心——**MCP server 实例随时增加、随时减少，client 永远找得到**。
> 配套示例：[NacosMcpServerExample](https://github.com/mist-river/jagent/blob/main/jagent-examples-mcp/jagent-mcp-nacos/jagent-mcp-nacos-server/src/main/java/com/jagent/examples/mcp/nacos/server/NacosMcpServerExample.java)（server 注册）、[NacosMcpConnectionRegistry](https://github.com/mist-river/jagent/blob/main/jagent-examples-mcp/jagent-mcp-nacos/jagent-mcp-nacos-client/src/main/java/com/jagent/examples/mcp/nacos/client/NacosMcpConnectionRegistry.java)（client 发现与订阅刷新）。文中所有日志均为真实运行输出。

## 一、写死地址的三个问题

回顾第三篇的 client 配置，连接信息就一行：

```properties
spring.ai.mcp.client.streamable-http.connections.enterprise.url=http://localhost:8080
```

这个 URL 在生产环境会遇到三个问题：

1. **地址会变**。容器调度、扩缩容、机房迁移，实例的 IP 和端口都不是稳定的。写死的地址在第一次漂移后就变成错误配置，只能改配置重启；
2. **多实例没法用**。server 部署两个实例分担流量，写死一个地址，另一个实例永远接不到请求；
3. **下线无感知**。实例挂了，client 还往旧地址发请求，报错、超时、重试，直到有人手动改配置。

三个问题的共同根源：**client 把「找到服务」这件事外包给了配置文件**。配置文件是死的，服务拓扑是活的。

这里要先区分一个概念，避免和第三篇的内容搅在一起。MCP 协议里的 `tools/list` 是**工具发现**——server 已经连上了，问它「你有哪些工具」。本文解决的是更靠前的一步：**服务发现**——server 在哪都不知道，怎么连？两层发现各归各管：协议管工具，注册中心管服务。MCP 协议没有、也不该有「服务实例在哪」这一部分，那是所有分布式系统共用的基础设施问题。

## 二、把地址交给注册中心

注册中心的职责三句话：**服务名 → 实例列表**、健康检查、变更推送。

- server 启动时把自己的地址报到注册中心，挂在服务名下；
- client 拿着服务名问注册中心要实例列表，拿到地址再去连；
- 实例上下线时，注册中心把变化推给订阅者，client 不用轮询。

服务名成为双方唯一的契约。地址、端口、实例数量全部变成运行期状态，配置里只留一个名字。

本文用 Nacos——阿里开源的注册中心兼配置中心，Java 生态的标准选择之一，Spring Cloud Alibaba 有对应集成。当然这不是唯一方案：Eureka、Consul、ZooKeeper、etcd 都具有相应能力，client 侧的逻辑换汤不换药。选 Nacos 的原因很简单：Spring Cloud 集成最顺，而且它是本文要演示的「注册 + 发现 + 推送」三件事都具备的典型。

整个方案如下所示：

```
MCP server 实例 ×N ──注册(服务名: jagent-mcp-nacos-server)──► Nacos
MCP client ──按服务名发现实例列表 / 订阅变更────────► Nacos
```

对比第三篇：client 侧多了一个「问注册中心」的动作，server 侧多了一个「报到」的动作，中间的 MCP 协议部分一个字没动。

## 三、server 侧：一行依赖

[NacosMcpServerExample](https://github.com/mist-river/jagent/blob/main/jagent-examples-mcp/jagent-mcp-nacos/jagent-mcp-nacos-server/src/main/java/com/jagent/examples/mcp/nacos/server/NacosMcpServerExample.java) 和第三篇的 server 一样是个空壳：

```java
@SpringBootApplication
public class NacosMcpServerExample {
    public static void main(final String[] args) {
        SpringApplication.run(NacosMcpServerExample.class, args);
    }
}
```

MCP 部分一字未改（`@McpTool` 工具、`POST /mcp` 端点照旧）。变化全部在依赖和配置：

- 依赖加一个 `spring-cloud-starter-alibaba-nacos-discovery`；
- 配置加服务名、注册中心地址，并把端口改成随机：

```properties
spring.application.name=jagent-mcp-nacos-server
server.port=0   # 随机端口：每个实例地址都不同，正是注册中心要解决的问题

spring.cloud.nacos.discovery.server-addr=127.0.0.1:8848
```

启动日志实录，注册是自动完成的：

```
[REGISTER-SERVICE] public registering service jagent-mcp-nacos-server with instance
  Instance{ip='192.168.3.26', port=62332, healthy=true, enabled=true, ...}
nacos registry, DEFAULT_GROUP jagent-mcp-nacos-server 192.168.3.26:62332 register finished
```

`server.port=0` 是刻意的：每个实例启动时随机挑一个端口。**端口是动态分配的**，client 除了查询注册中心，没有别的办法获取它。

## 四、client 侧：发现的实现

client 侧不引入 Spring Cloud，直接用 nacos-client SDK 的 `NamingService`：按服务名查实例、订阅变更，这两个动作都由它提供。整个 client 只有两部分：一个配置类、一个连接注册表。

### 4.1 构建 NacosNamingService

```java
@Configuration
public class NacosNamingConfiguration {
    @Bean(destroyMethod = "shutDown")
    public NacosNamingService nacosNamingService(
            @Value("${jagent.nacos.server-addr}") final String serverAddr) throws NacosException {
        final Properties properties = new Properties();
        properties.setProperty(PropertyKeyConst.SERVER_ADDR, serverAddr);
        return new NacosNamingService(properties);
    }
}
```

### 4.2 连接注册表：发现 + 订阅 + 对账

核心是 [NacosMcpConnectionRegistry](https://github.com/mist-river/jagent/blob/main/jagent-examples-mcp/jagent-mcp-nacos/jagent-mcp-nacos-client/src/main/java/com/jagent/examples/mcp/nacos/client/NacosMcpConnectionRegistry.java)，职责一句话：**以 Nacos 的实例列表为准，维护 MCP 连接集合**。

启动时分两步，顺序不能反：

```java
@PostConstruct
public void start() throws NacosException {
    // 先订阅，再刷新：初始拉取和订阅生效之间，不会有实例变化漏掉
    namingService.subscribe(serviceName, new EventListener() {
        @Override
        public void onEvent(final Event event) {
            if (event instanceof NamingEvent) {
                refresh();   // 实例列表变了 → 全量对账
            }
        }
    });
    refresh();
}
```

刷新就是做对比——把「注册中心说现在有哪些实例」和「我手上有哪些连接」做差集：

```java
public void refresh() {
    final List<Instance> instances = namingService.selectInstances(serviceName, true); // 只取健康实例
    // 1) 关掉已下线实例的连接
    // 2) 为新实例建连接
}
```

为每个新实例建连接的代码，是第三篇「手动构建 MCP 连接」的直接复用：

```java
private McpSyncClient connect(final Instance instance) {
    final String url = "http://" + instance.getIp() + ":" + instance.getPort() + "/mcp";
    final HttpClientStreamableHttpTransport transport =
            HttpClientStreamableHttpTransport.builder(url).build();
    final McpSyncClient client = McpClient.sync(transport).build();
    client.initialize();   // 握手，第三篇 2.2 节的报文
    return client;
}
```

`instance.getIp() + ":" + instance.getPort()` 就是唯一的新东西：**地址来自注册中心返回的实例，而不是配置文件**。

工具汇总也变成动态的：

```java
public List<ToolCallback> getToolCallbacks() {
    return SyncMcpToolCallbackProvider.syncToolCallbacks(new ArrayList<>(clients.values()));
}
```

每次调用都基于当前的连接集合实时拉取——实例变了，工具清单下一次自然跟着变，没有缓存要失效。到这里，第三篇静态配置版的 `SyncMcpToolCallbackProvider` 被整个替换成了「查询注册中心」的版本。

### 4.3 订阅刷新是怎么转起来的

订阅这条线值得单独看一下，因为它是「实例下线无感知」的解决方案。Nacos 客户端与服务端之间有一条 gRPC 长连接，实例上下线时服务端**主动推送**：

```
Receive server push request, request = NotifySubscriberRequest   ← 服务端推送
removed ips(1) ... port 63723                                    ← 变化的实例
Nacos 实例列表变化，刷新 MCP 连接                                 ← EventListener 回调
实例 192.168.3.26:63723 已下线，关闭 MCP 连接
MCP 连接刷新完成：当前 1 个实例
```

推送 → 回调 → 对比 → 关闭连接，整条链没有任何轮询。对比写死 URL 的方案，这就是「等配置改」和「自己就恢复了」的区别。

## 五、实测：一次上线，一次下线

本地 docker 起一个 Nacos 3.0.3（standalone，关鉴权），然后按顺序操作。client 从头到尾没有重启，下面是它的日志时间线（节选）：

**① client 启动**：发现 1 个实例，2 个工具，模型回答成功。

```
实例 192.168.3.26:62332 上线，MCP 连接建立（serverInfo=jagent-mcp-nacos-server@1.0.0）
MCP 连接刷新完成：当前 1 个实例
汇总的 MCP 工具（2 个）：
  getEmployeeContact - 查询员工联系方式与所属部门
  searchKnowledgeBase - 搜索公司内部知识库，返回匹配的条目内容
模型回答：公司 API 网关（gateway.internal）提供统一鉴权、限流与路由功能，接入需在网关后台申请应用并订阅所需 API。
```

**② 再起一个 server 实例**（随机端口 63723）：client 收到推送，自动建连。

```
Receive server push request, request = NotifySubscriberRequest
current ips:(2) service: DEFAULT_GROUP@@jagent-mcp-nacos-server
Nacos 实例列表变化（jagent-mcp-nacos-server），刷新 MCP 连接
实例 192.168.3.26:63723 上线，MCP 连接建立
MCP 连接刷新完成：当前 2 个实例
```

**③ 杀掉实例 B**：client 再次收到推送，自动关连接。

```
Receive server push request, request = NotifySubscriberRequest
removed ips(1) ... port 63723
Nacos 实例列表变化（jagent-mcp-nacos-server），刷新 MCP 连接
实例 192.168.3.26:63723 已下线，关闭 MCP 连接
MCP 连接刷新完成：当前 1 个实例
```

从 ② 到 ③，client 进程没有动过，连接集合 1 → 2 → 1 全部是它自己完成的。第三节里「地址会变」「多实例」「下线无感」三个问题，在日志里一一对应：随机端口注册、两个实例并存、杀进程秒级收敛。

## 六、小结

- **两层发现各归各管**：MCP 协议负责工具发现（`tools/list`），注册中心负责服务发现（服务名 → 实例列表）；
- **server 侧**：一个依赖 + 一个服务名，注册全自动；
- **client 侧**：注册表的本质是「以注册中心为准的对账」——先订阅后刷新、新增建连接、下线关连接；连接与工具清单都变成运行期状态；
- **推送优于轮询**：gRPC 长连接上的实例变更推送让下线收敛到秒级，这是「无感知」的来源；
- **生产注意**：示例把多个实例的工具全部汇总，但 `SyncMcpToolCallbackProvider.syncToolCallbacks(...)` 生成工具名时默认不加前缀，多个实例返回同名工具会报 `Multiple tools with the same name`；真实场景一般会在多实例里挑一个调用，或按工具路由；

下一篇把工具清单也交给注册中心：Nacos MCP Registry。server 注册时把工具元数据一并写入 Nacos，client 从注册中心读取工具列表，调用时仍然连接 server。
