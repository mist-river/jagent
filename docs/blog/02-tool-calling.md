# tool的两种注册方式与 Schema 设计

> 本文是 JAgent 系列的第二篇。第一篇剖析了 function calling 的协议原理——三步协作、`tool_call_id`、上下文重放。本文详细介绍下：**工具怎么注册给模型、Schema 怎么设计**。
> 配套示例：[ToolCallingExample](https://github.com/mist-river/jagent/blob/main/jagent-examples/src/main/java/com/jagent/examples/toolcalling/ToolCallingExample.java) 它用两种注册方式声明两个工具（天气 + 日期），一次调用演示模型在多工具间的自主选择。

## 一、注册的本质：把「说明书」交给模型

第一篇讲过：模型唯一了解工具的渠道，是请求里 `tools` 数组中的静态声明——`name`、`description`、`parameters`（JSON Schema）。它看不到你的代码，也碰不到你的对象。

所以「注册工具」这件事的本质，是把这三个要素**组装出来**，交给客户端，由客户端序列化进请求。在 Spring AI 里，这三要素打包成一个类型：

```java
ToolDefinition.builder()
        .name("today")                          // 模型看到的工具名
        .description("返回今天的日期（ISO-8601）") // 模型判断「何时用」的依据
        .inputSchema("""{"type":"object",...}""") // 参数长什么样
        .build();
```

`ToolDefinition` 是工具的**静态声明**，与执行代码分离。组装它的方式有两种，正好对应两条路线：

1. **声明式**：`@Tool` 注解 POJO，Schema 由框架从方法签名自动生成；
2. **命令式**：`MethodToolCallback` 手工构建，Schema 由你手写。

两条路线最终产物完全一样——都是 `ToolCallback`，都序列化成 `tools[].function`。区别只在「谁写 Schema、代价是什么」。下面分别展开。

## 二、路线一：`@Tool` 注解，Schema 自动生成

把普通方法变成模型可调用的工具，只需要一个注解：

```java
public static class WeatherTools {

    @Tool(description = "查询指定城市今天的天气")
    public String getWeather(final String city) {
        return city + " 今天晴，12~20 摄氏度（示例数据）";
    }
}

client.prompt("北京今天天气怎么样？")
      .tools(new WeatherTools())   // 整个对象丢进去
      .call().content();
```

框架在背后做了四件事：

- **工具名**：方法名 `getWeather` 即 `name`；
- **用途描述**：注解的 `description` 原样写入；
- **参数 Schema**：反射方法签名生成——`String city` 映射为 `{"city": {"type": "string"}}`；
- **参数名**：靠编译参数 `-parameters` 保留下来（没开这个开关，参数名会变成 `arg0`，模型就要猜了）。

实际生成的 Schema 长这样（实测 `ToolCallbacks.from(new WeatherTools())` 输出）：

```json
{
  "$schema" : "https://json-schema.org/draft/2020-12/schema",
  "type" : "object",
  "properties" : {
    "city" : {
      "type" : "string"
    }
  },
  "required" : [ "city" ],
  "additionalProperties" : false
}
```

请盯住一个细节：`city` 这个参数**没有 description**。类型、必填、参数名都齐了，但「城市名是什么意思、该填什么格式」这些信息丢失了——注解只给了工具级的描述，参数级是空白。这恰恰是自动生成的边界：**框架只能从签名推断「形」，推断不出「义」**。

好在 Spring AI 提供了补丁——`@ToolParam`：

```java
@Tool(description = "查询指定城市今天的天气")
public String getWeather(
        @ToolParam(description = "城市名，例如 北京", required = true) final String city) { ... }
```

加上之后，生成的 Schema 里参数描述就出现了：

```json
"city" : {
  "type" : "string",
  "description" : "城市名，例如 北京"
}
```

### 自动生成的边界在哪

签名能表达的，自动生成都能覆盖：参数类型（String / int / 对象）、必填（非 Optional 即 required）、嵌套结构。但下面这些，签名表达不了：

- **枚举约束**：「温度单位只能是 celsius 或 fahrenheit」；
- **取值范围**：`price` 必须大于 0；
- **格式约定**：日期必须是 ISO-8601 字符串；
- **默认值**：缺省时该填什么。

这些是**业务语义**，只存在于你的脑子里和实现代码里。自动生成无法凭空得到它们。什么时候这些约束重要，什么时候可以没有，就是路线选择的依据了——第四、五节展开。

## 三、路线二：`MethodToolCallback`，手写 Schema

命令式路线不依赖注解，三样东西都显式给出：

```java
public interface DateTool {
    String today();
}

public static final class DateToolImpl implements DateTool {
    @Override
    public String today() {
        return LocalDate.now().toString();
    }
}

final MethodToolCallback dateCallback = MethodToolCallback.builder()
        .toolDefinition(ToolDefinition.builder()
                .name("today")
                .description("返回今天的日期（ISO-8601）")
                .inputSchema("""
                        {"type":"object","properties":{},"required":[]}
                        """)
                .build())
        .toolMethod(DateTool.class.getMethod("today"))   // 接口方法 = 契约
        .toolObject(new DateToolImpl())                  // 实现对象 = 执行
        .build();
```

拆开看这个 builder 的三个部分：

| 部分 | 作用 | 谁负责 |
| --- | --- | --- |
| `toolDefinition` | 模型的「说明书」：名字、描述、手写 Schema | 你，逐字写 |
| `toolMethod` | 声明参数与返回类型的**接口方法** | 契约，可评审、可版本化 |
| `toolObject` | 真正干活的实现对象 | 实现，随便换 |

与 `@Tool` 相比，最大的结构性差异是**契约与实现分离**：`DateTool` 接口是给团队看的契约，`DateToolImpl` 是内部实现。模型能调用什么、参数长什么样，一眼可见、可以走评审流程——而 `@Tool` 的契约散落在实现类的注解里。

手写 Schema 的表达力没有上限。以温度单位为例，自动生成只能写出 `{"unit": {"type": "string"}}`，手写可以收紧到：

```json
{
  "type": "object",
  "properties": {
    "unit": {
      "type": "string",
      "description": "温度单位",
      "enum": ["celsius", "fahrenheit"],
      "default": "celsius"
    }
  },
  "required": ["unit"]
}
```

模型从此只能在这两个值里选——它不是「看到建议后乖乖照做」，而是输出 `kelvin` 时调用方可以当场拒绝。约束越具体，模型违约的余地越小（第一篇第六节的幻觉防御，从这里就开始起作用了）。

当然，手写有手写的代价：**Schema 与代码脱钩**。方法签名改了（参数增删、类型变更），手写的 Schema 不会跟着变，丢失同步的 Schema 比没有 Schema 更糟——模型照着一张过期的说明书调用，参数对不上，循环里全是异常。选这条路，意味着你要把 Schema 当接口文档一样维护。

## 四、Schema 设计：这是写给模型看的提示词

无论哪条路线，最终呈现在模型面前的都是同一份 JSON Schema。设计它的时候，记住一个事实：**Schema 的 description 字段是提示词的一部分**，它的读者是模型，不是人。

### 工具级描述决定「何时调用」

对比两种写法：

- 「查询天气」——模型不知道这工具能干嘛，可能该调不调、不该调乱调；
- 「查询指定城市今天的天气，返回天气状况与气温」——模型知道能力边界，判断「何时用」的准确率明显上升。

工具级描述应该回答三个问题：**干什么、输入什么、返回什么**。只写「干什么」是最常见的偷懒，代价是模型的调用意愿和参数质量一起下降。

### 参数级描述决定「填什么」

`@ToolParam` 或者手写 Schema 里，每个参数都应该有描述。同样是城市名：

- `{"city": {"type": "string"}}`——模型可能填「北京」、可能填「北京市海淀区」、可能填拼音「beijing」；
- `{"city": {"type": "string", "description": "城市名，例如 北京"}}`——示例本身就是格式契约，模型会模仿。

描述里放一个**典型示例**，比任何格式说明都有效：模型擅长模仿，胜过理解约束。

### 约束是防违约的工程手段

`enum`、`required`、类型本身，都是调用方的**校验依据**。回忆第一篇：模型输出的一切都不可信，调用方拿到 `arguments` 后要反序列化校验。Schema 写得越具体：

- 模型生成时越有章可循（描述与枚举本身就是提示）；
- 调用方校验时越容易发现违约（校验规则直接从 Schema 里来）。

一句话：**Schema 的上限是提示词质量，下限是校验规则**。两头都服务于同一件事——让模型的输出落在你可处理的范围内。

## 五、怎么选：两条路线的边界

没有绝对优劣，只有场景匹配：

| 考量 | `@Tool` 自动生成 | `MethodToolCallback` 手写 |
| --- | --- | --- |
| 样板代码 | 最少，一个注解起步 | 多：接口 + 实现 + builder 三件套 |
| Schema 与代码同步 | 自动同步，重构改名即更新 | 手动同步，丢失同步风险自担 |
| 参数语义 | `@ToolParam` 可补描述 | 描述与示例随意写 |
| 业务约束 | 无法表达枚举/范围/默认值 | 完整表达 |
| 契约可评审性 | 散落在注解里 | 独立接口，显式可审查 |
| 适用 | 内部业务工具、快速验证 | 对外工具、跨团队契约、需要严格校验 |

jagent-runtime 选择的是手写路线：`RuntimeTool` 接口 + `@ToolSpec` 注解，`inputSchema` 是必填的 JSON Schema 字符串：

```java
public interface MyTool extends RuntimeTool {

    @ToolSpec(description = "查询今天天气", inputSchema = """
            {"type":"object","properties":{"city":{"type":"string","description":"城市名"}},"required":["city"]}""")
    String weather(String city);
}
```

理由就是上表的最后两行：运行时工具是**对外暴露的契约**——工具名、描述、Schema 要能文档化、能评审、能跨实现共享；同时运行时场景下模型输出必须严格校验，约束要写死在 Schema 里。`ToolCallbackAdapter` 再把接口方法映射为 `MethodToolCallback`，走的是与示例完全相同的构建路径。

实践中常见的是**混合路线**：先用 `@Tool` 快速起步，把自动生成的 Schema 打印出来审查（`ToolCallbacks.from(...)` 即可拿到），发现需要约束时再迁移到手写。迁移成本不高——两条路线的产物都是 `ToolCallback`，调用侧一行都不用改。

## 六、多工具声明与模型的选择

工具注册的另一个维度是**数量**。`ChatClient.tools(...)` 是可变参数，一次声明多个工具，模型按对话内容自主选择：

```java
client.prompt("北京今天天气怎么样？今天是几号？")
      .tools(weatherTools, dateCallback)   // 两个工具一次声明
      .call().content();
```

配套示例的真实运行输出（llm-proxy → qwen3.7-plus）：

```
今天是 2026 年 12 月 10 日。
北京今天的天气是晴天，气温在 12°C 到 20°C 之间。
```

模型自主调用了两个工具并分别执行，回答涵盖两个问题。这里有个随工具数量增长的规律：**工具越多，模型的选择越依赖描述质量**。五个工具里选一个，靠的是五个 `description` 之间的区分度——两个工具都写着「查询信息」，模型就只能靠运气了。工具多了之后，描述的职责从「说清自己」升级为「说清自己与别人的区别」。

## 七、小结

- 注册的本质是把 `{name, description, parameters}` 三要素组装成 `ToolDefinition`，交给客户端序列化进请求；
- `@Tool` 自动生成的边界在于「形」：类型、必填、嵌套都能从签名推断；「义」——枚举、范围、格式、示例——只能靠手写或 `@ToolParam` 补充；
- 手写 Schema 的代价是维护同步，收益是完整表达力与契约可评审性；jagent-runtime 因此选择 `@ToolSpec` 手写路线；
- Schema 是写给模型看的提示词：描述决定「何时调用」，参数示例决定「填什么」，约束决定「违约能不能被当场抓住」；
- 多工具场景下，描述的区分度决定模型的选择质量。

下一篇进入跨进程的工具消费：MCP server / client——工具注册这件事，从进程内扩展到网络上。
