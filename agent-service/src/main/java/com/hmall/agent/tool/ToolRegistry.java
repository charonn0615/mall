package com.hmall.agent.tool;

import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 固定白名单注册表，不支持反射、任意 URL、SQL 或动态类加载。 */
@Component
public class ToolRegistry {

    private final Map<String, AgentTool<?, ?>> tools;

    public ToolRegistry(List<AgentTool<?, ?>> registeredTools) {
        // 启动时拒绝重复工具名和非 READ 权限，避免运行中出现权限漂移。
        Map<String, AgentTool<?, ?>> discovered = new LinkedHashMap<>();
        if (registeredTools != null) {
            for (AgentTool<?, ?> tool : registeredTools) {
                if (tool == null || tool.definition() == null) {
                    throw new IllegalStateException("工具定义不能为空");
                }
                ToolDefinition definition = tool.definition();
                if (definition.getPermission() != ToolPermission.READ) {
                    throw new IllegalStateException("MVP 只允许注册 READ 工具");
                }
                if (discovered.put(definition.getName(), tool) != null) {
                    throw new IllegalStateException("重复工具名: " + definition.getName());
                }
            }
        }
        this.tools = Collections.unmodifiableMap(discovered);
    }

    public Optional<AgentTool<?, ?>> find(String name) {
        if (name == null || name.trim().isEmpty()) {
            return Optional.empty();
        }
        return Optional.ofNullable(tools.get(name));
    }

    public List<ToolDefinition> definitions() {
        return tools.values().stream()
                .map(AgentTool::definition)
                .collect(java.util.stream.Collectors.toList());
    }

    public int size() {
        return tools.size();
    }
}
