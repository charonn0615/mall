package com.hmall.agent.tool;

import java.util.Objects;

/** 提供给模型的工具元数据，权限字段确保 MVP 只发布 READ 工具。 */
public final class ToolDefinition {

    private final String name;
    private final String description;
    private final String jsonSchema;
    private final ToolPermission permission;

    public ToolDefinition(String name, String description, String jsonSchema, ToolPermission permission) {
        this.name = Objects.requireNonNull(name, "name");
        this.description = Objects.requireNonNull(description, "description");
        this.jsonSchema = Objects.requireNonNull(jsonSchema, "jsonSchema");
        this.permission = Objects.requireNonNull(permission, "permission");
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public String getJsonSchema() {
        return jsonSchema;
    }

    public ToolPermission getPermission() {
        return permission;
    }
}
