# 从「只会说话」到「能干活」：Function Calling 原理剖析

> 本文是 JAgent 系列的第一篇。JAgent 是一个基于 Spring AI 的 Java Agent 脚手架（[github.com/mist-river/jagent](https://github.com/mist-river/jagent)），本系列结合仓库里的示例代码，逐层剖析 LLM 应用的核心机制。本文聚焦最底层的协议：**function calling 到底是怎么运作的**。

> 配套示例：[FunctionCallingExample](https://github.com/mist-river/jagent/blob/main/jagent-examples/src/main/java/com/jagent/examples/functioncalling/FunctionCallingExample.java)

## 一、先明确一个问题：模型没有「调用」任何函数

很多人第一次接触 function calling 时，脑海中浮现的画面是：模型内部有一个函数表，需要时按下按钮，函数就执行了。

这是完全错误的。

LLM 是一个自回归文本生成器，它唯一的能力是**预测下一个 token**。它不能查数据库、不能调 API、不能执行任何代码。「Function calling」这个名字带有强烈的误导性——它不是一个函数调用机制，而是一套**约定俗成的对话协议**：

1. 调用方把「函数目录」（带 JSON Schema 的说明）塞进请求里；
2. 模型在合适的时候，输出一段**结构化的文本**，表达「我想调用这个函数，参数是这些」；
3. 调用方解析这段文本，**自己**去执行函数，再把结果作为消息回填；
4. 模型看到结果，继续生成。

打个比方：模型不是自己伸手去按开关，而是说了一句「请帮我把开关按到 ON」，按开关这件事从头到尾由调用方完成。

理解这一点，后面所有架构决策才有立足点。

## 二、协议三步：一次完整的「工具调用」

以 OpenAI Chat Completions 协议为例，一次工具调用拆成三步。注意每一步都是一次**独立的 HTTP 请求**。

### 第一步：声明工具

调用方在请求里带上 `tools` 数组，告诉模型「你有这些函数可以用」：

```json
{
  "model": "gpt-4o",
  "messages": [
    { "role": "user", "content": "北京今天天气怎么样？" }
  ],
  "tools": [
    {
      "type": "function",
      "function": {
        "name": "get_weather",
        "description": "查询指定城市今天的天气",
        "parameters": {
          "type": "object",
          "properties": {
            "city": { "type": "string", "description": "城市名" }
          },
          "required": ["city"]
        }
      }
    }
  ]
}
```

这里的关键是 `parameters`：一份 JSON Schema。它告诉模型两件事——函数长什么样（参数、类型、必填项），以及**输出参数时必须长成什么样**。

### 第二步：模型表达意图

模型判断「这个问题需要查天气」，于是它**不生成正文**，而是返回工具调用意图：

```json
{
  "choices": [
    {
      "finish_reason": "tool_calls",
      "message": {
        "role": "assistant",
        "content": null,
        "tool_calls": [
          {
            "id": "call_9a8b7c6d",
            "type": "function",
            "function": {
              "name": "get_weather",
              "arguments": "{\"city\":\"北京\"}"
            }
          }
        ]
      }
    }
  ]
}
```

请盯住几个细节：

- `content` 是 `null`——模型这一轮没有生成任何正文，它的全部输出就是这段结构化的「调用意图」；
- `arguments` 是**字符串**，内容是一段 JSON 文本——模型本质上仍然只是在「写字」，只不过写的是 JSON；
- `id` 是模型自己生成的唯一标识，第三步会用到；
- `finish_reason` 是 `tool_calls`，标志着「话没说完，等工具结果」。

### 第三步：回填结果

调用方解析出 `name` 和 `arguments`，**自己执行** `get_weather("北京")`，然后把结果作为一条 `tool` 角色的消息追加到 `messages` 里，发起第二次请求：

```json
{
  "messages": [
    { "role": "user", "content": "北京今天天气怎么样？" },
    {
      "role": "assistant",
      "content": null,
      "tool_calls": [ { "id": "call_9a8b7c6d", "type": "function", "function": { "name": "get_weather", "arguments": "{\"city\":\"北京\"}" } } ]
    },
    {
      "role": "tool",
      "tool_call_id": "call_9a8b7c6d",
      "content": "北京今天晴，12~20 摄氏度"
    }
  ]
}
```

第二次请求里，模型看到完整的上下文（用户的提问、自己刚才的调用意图、工具返回的结果），于是生成最终回答：

```json
{
  "choices": [
    {
      "finish_reason": "stop",
      "message": { "role": "assistant", "content": "北京今天晴，气温 12~20 摄氏度。" }
    }
  ]
}
```

三步加起来就是业界俗称的「一次工具调用」，但实际上发生了**两次模型推理 + 一次本地函数执行**。

## 三、两个决定架构走向的问题

### 问题 1：`tool_call_id` 为什么存在？

因为模型可以在**一轮响应里表达多个调用意图**。想象一个「查两城天气并比较」的问题：

```json
{
  "tool_calls": [
    { "id": "call_aaa", "function": { "name": "get_weather", "arguments": "{\"city\":\"北京\"}" } },
    { "id": "call_bbb", "function": { "name": "get_weather", "arguments": "{\"city\":\"上海\"}" } }
  ]
}
```

两个调用并行执行，结果回填时**先后顺序不确定**。如果没有 `id` 做关联，模型就分不清哪个结果对应哪个请求。所以协议规定：回填消息必须携带 `tool_call_id`，与请求一一对应——第三步的 JSON 里，`tool_call_id` 就是原样抄回的 `call_9a8b7c6d`。

Spring AI 同样保留这层关联：`ToolResponseMessage.ToolResponse` 构造时就要求传入 `id`，序列化到协议层即 `{"role":"tool","tool_call_id":id,"content":...}`。

### 问题 2：模型明明无状态，为什么「记得」上一轮？

因为**上下文重放**。上面第三步的第二次请求，`messages` 数组把用户提问、模型调用意图、工具结果**全量**重新发送了一遍。模型不是「记住」了，而是每次推理前都重新读一遍完整历史。

这个事实有两个直接推论：

1. **成本线性膨胀**：一个 10 轮的工具循环，最后一轮要把前 9 轮的所有 token 再付一次钱；
2. **压缩是刚需**：当工具返回大段文本（比如文档检索结果）时，历史会迅速膨胀，必须想办法压缩——这正是上下文压缩技术要解决的问题，本系列第五、六篇会展开。

## 四、JSON Schema：为什么不用自然语言描述工具？

既然模型「只是在写字」，那用自然语言描述函数（「有一个查天气的函数，参数是城市名」）不就行了吗？为什么必须是 JSON Schema？

因为**调用方要能解析**。自然语言描述下，模型输出可能是「北京」，可能是「城市：北京」，可能是「查询北京天气」——每一次输出都可能不同，调用方无法稳定地提取参数。JSON Schema 的作用是**约束模型的输出结构**，让「写字」变得可预测：

- 字段名、类型、必填项都写死在 schema 里，模型照单输出；
- 调用方拿到 `arguments` 字符串后可以直接反序列化成强类型对象；
- schema 里的 `description` 也是提示词的一部分——它指导模型**何时**调用、参数该填什么。写「查询指定城市今天的天气」和写「查询天气」两种描述，模型的调用行为会明显不同。

所以一份好的工具声明是**面向模型的可读性 + 面向代码的可解析性**的统一。第二篇会展开讲：schema 自动生成与手写的取舍。

## 五、流式下的细节：arguments 是分片拼出来的

在流式（SSE）场景下，模型边生成边返回。工具调用的 arguments 不是一次性到达的，而是作为增量 delta 分片返回：

```json
{ "delta": { "tool_calls": [ { "index": 0, "id": "call_9a8b", "function": { "name": "get_weather", "arguments": "{\"ci" } } ] } }
{ "delta": { "tool_calls": [ { "index": 0, "function": { "arguments": "ty\":\"北" } } ] } }
{ "delta": { "tool_calls": [ { "index": 0, "function": { "arguments": "京\"}" } } ] } }
```

客户端必须按 `index` 聚合分片，拼出完整的 `arguments` 字符串后再反序列化。Spring AI 在 `ChatModel` 层已经完成了这个聚合工作——你拿到的 `AssistantMessage.ToolCall` 里 arguments 永远是完整字符串。但如果你裸写 HTTP 客户端，这个坑必须自己踩。

## 六、幻觉与防御：调用方必须校验

协议只是「约定」，模型**可能违约**。真实场景里至少有两类违约：

1. **编造工具名**：模型输出了一个 `tools` 数组里根本不存在的函数名。调用方的标准防御是按名字查表——查不到就按错误处理，而不是把 `null` 一路传下去最终变成 NullPointerException；
2. **参数不符合 schema**：模型给了参数，但类型不对或缺少必填字段。反序列化会失败，同样要走异常处理。

一个稳健的循环必须把「模型的输出不可信」作为默认前提：**任何 tool_calls 都要校验，任何工具执行都要捕获异常**。

## 七、协议概念与 Spring AI 类型的映射

理解了协议再看 Spring AI 的 API，一切都顺理成章：

| 协议层（OpenAI） | Spring AI 2.x | 说明 |
| --- | --- | --- |
| `tools[].function` | `ToolDefinition`（name / description / inputSchema） | 工具的静态声明 |
| 工具的可执行代码 | `ToolCallback`（含 `getToolDefinition()`） | 声明 + 执行的统一体 |
| 请求携带工具列表 | `ToolCallingChatOptions.toolCallbacks(...)` | 挂到 `Prompt` 的 options 上 |
| 响应 `tool_calls[]` | `AssistantMessage.ToolCall`（id / type / name / arguments） | 一一对应 |
| 回填 `role: tool` | `ToolResponseMessage`（含 `ToolResponse(id, name, responseData)`） | `tool_call_id` 原样带回 |

这张表里的映射由 Spring AI 完成：`@Tool` 注解的 POJO 方法会被自动包装成 `ToolCallback`，也可以手工构造 `MethodToolCallback`——两条路的取舍是下一篇的主题。

## 八、小结

- Function calling 不是「模型执行函数」，而是**三次协作**：调用方声明工具 → 模型输出结构化调用意图 → 调用方执行并回填；
- 循环、校验、防幻觉——这些都不在协议里，**全部是调用方的工程职责**；
- 模型的输出不可信（可能编造工具名、参数），防御必须内建于循环之中；
- 理解了「模型是无状态的、每轮都是上下文重放」，成本与压缩问题就都顺理成章了。

下一篇进入工具注册的工程细节：`@Tool` 注解 POJO 与手工 `MethodToolCallback` 两种方式各有什么取舍，JSON Schema 手写与自动生成的边界在哪里。
