package com.jagent.examples.mcp.nacos.server;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Map;

/**
 * Simulated enterprise systems exposed as MCP tools.
 *
 * <p>Identical to {@code EnterpriseApiTools} in the jagent-mcp-server module:
 * in a real deployment these methods would call internal APIs (knowledge base
 * search, employee directory); the in-memory data keeps the example runnable
 * offline and shows only the contract: the MCP layer wraps existing business
 * capabilities, it does not reimplement them.
 *
 * <p>Each {@code @McpTool} method becomes one tool in the server's tool list; the
 * JSON schema of its arguments is generated from the parameter metadata.
 */
@Component
public class EnterpriseApiTools {

    private static final Map<String, String> KNOWLEDGE_BASE = Map.of(
            "api 网关", "公司 API 网关（gateway.internal）负责统一鉴权、限流与路由；"
                    + "接入需在网关后台申请应用，并选择订阅的 API 列表。",
            "单点登录", "SSO 基于 OIDC 协议，登录地址 sso.internal；"
                    + "后端服务通过 /oauth2/userinfo 接口获取当前用户信息。",
            "发布流程", "生产发布走 CI 流水线：合入 main 分支后自动构建镜像，"
                    + "由值班同学在发布平台确认灰度与全量。");

    private static final Map<String, String> EMPLOYEE_DIRECTORY = Map.of(
            "张伟", "张伟（zhangwei）· 平台架构部 · zhangwei@example.internal · 值班群：平台架构值班",
            "李娜", "李娜（lina）· 基础服务部 · lina@example.internal · 值班群：基础服务值班");

    /** Knowledge base search, backed by an in-memory index (mock of the internal API). */
    @McpTool(name = "searchKnowledgeBase", description = "搜索公司内部知识库，返回匹配的条目内容")
    public String searchKnowledgeBase(
            @McpToolParam(description = "搜索关键词，例如「API 网关」", required = true) final String query) {
        final String normalized = query.trim().toLowerCase(Locale.ROOT);
        return KNOWLEDGE_BASE.entrySet().stream()
                .filter(e -> e.getKey().contains(normalized))
                .map(e -> "【" + e.getKey() + "】" + e.getValue())
                .findFirst()
                .orElse("知识库中没有找到与「" + query + "」相关的条目");
    }

    /** Employee directory lookup, backed by an in-memory table (mock of the internal API). */
    @McpTool(name = "getEmployeeContact", description = "查询员工联系方式与所属部门")
    public String getEmployeeContact(
            @McpToolParam(description = "员工姓名", required = true) final String name) {
        return EMPLOYEE_DIRECTORY.getOrDefault(name.trim(),
                "通讯录中没有找到「" + name + "」，请确认姓名是否正确");
    }
}
