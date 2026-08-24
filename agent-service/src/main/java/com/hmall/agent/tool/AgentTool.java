package com.hmall.agent.tool;

/** 所有 Agent 工具必须通过此接口暴露定义和受控执行入口。 */
public interface AgentTool<I, O> {

    ToolDefinition definition();

    ToolResult<O> execute(I input, ToolContext context);
}
