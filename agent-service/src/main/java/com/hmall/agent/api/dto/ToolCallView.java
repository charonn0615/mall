package com.hmall.agent.api.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 对外返回的工具调用摘要，不暴露原始参数和异常堆栈。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ToolCallView {

    private String name;
    private boolean success;
    private String errorCode;
}
