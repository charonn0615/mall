# Agent 只读工具契约

本文档是 Agent 工具白名单的固定契约。每个工具都要求已登录用户上下文；`userId` 不属于模型可信输入，服务端必须从网关透传的 `user-info` 和 `UserContext` 获取当前用户。

## 通用约束

- 权限：全部工具均为 `READ`，MVP 不注册 `WRITE` 工具。
- 超时：单次工具调用默认 2000 ms；超时返回 `TOOL_TIMEOUT`。
- 错误：下游 4xx/5xx 或 Feign 异常统一返回 `DOWNSTREAM_ERROR`，不暴露堆栈、内部地址或凭据。
- 参数：未知字段、空参数、非法分页、负价格、过长字符串和伪造 `userId` 均返回 `INVALID_ARGUMENT` 或 `IDENTITY_MISMATCH`。
- 输出：只返回 Agent 展示所需摘要，不返回密码、JWT、支付密码、银行卡号或内部数据库字段。

## `searchItems`（READ）

用途：按关键词、类目、品牌和价格区间查询商品，不能执行写操作。

输入 JSON：

```json
{
  "key": "耳机",
  "category": "数码",
  "brand": "示例品牌",
  "minPrice": 0,
  "maxPrice": 10000,
  "pageNo": 1,
  "pageSize": 10
}
```

JSON Schema（字段可选，但至少应提供一个查询条件或使用默认分页）：

```json
{
  "type": "object",
  "additionalProperties": false,
  "properties": {
    "key": {"type": "string", "maxLength": 100},
    "category": {"type": "string", "maxLength": 50},
    "brand": {"type": "string", "maxLength": 50},
    "minPrice": {"type": "integer", "minimum": 0},
    "maxPrice": {"type": "integer", "minimum": 0},
    "pageNo": {"type": "integer", "minimum": 1, "default": 1},
    "pageSize": {"type": "integer", "minimum": 1, "maximum": 50, "default": 10}
  }
}
```

输出 JSON：

```json
{
  "items": [{"id": 1001, "name": "蓝牙耳机", "price": 9900, "brand": "示例品牌", "category": "数码"}],
  "pageNo": 1,
  "pageSize": 10,
  "total": 1
}
```

身份：已登录用户；搜索结果不因用户身份改变。错误码：`INVALID_ARGUMENT`、`TOOL_TIMEOUT`、`DOWNSTREAM_ERROR`。

## `getItemDetail`（READ）

用途：查询单个商品的展示详情。

输入 JSON：

```json
{"itemId": 1001}
```

JSON Schema：

```json
{"type":"object","additionalProperties":false,"required":["itemId"],"properties":{"itemId":{"type":"integer","minimum":1}}}
```

输出 JSON：

```json
{"id":1001,"name":"蓝牙耳机","price":9900,"brand":"示例品牌","category":"数码","description":"商品展示摘要"}
```

身份：已登录用户。错误码：`INVALID_ARGUMENT`、`NOT_FOUND`、`TOOL_TIMEOUT`、`DOWNSTREAM_ERROR`。

## `queryMyCart`（READ）

用途：查询当前登录用户的购物车摘要。服务端忽略一切模型提供的用户标识。

输入 JSON：

```json
{}
```

JSON Schema：

```json
{"type":"object","additionalProperties":false,"properties":{}}
```

输出 JSON：

```json
{"items":[{"itemId":1001,"itemName":"蓝牙耳机","quantity":1,"unitPrice":9900}],"totalAmount":9900}
```

身份：必须存在当前登录用户 `user-info`；不接受 `userId` 参数。错误码：`UNAUTHORIZED`、`INVALID_ARGUMENT`、`TOOL_TIMEOUT`、`DOWNSTREAM_ERROR`。

## `queryMyOrder`（READ）

用途：查询当前登录用户自己的订单摘要。

输入 JSON：

```json
{"orderId": "O202608170001"}
```

JSON Schema：

```json
{"type":"object","additionalProperties":false,"required":["orderId"],"properties":{"orderId":{"type":"string","minLength":1,"maxLength":64}}}
```

输出 JSON：

```json
{"orderId":"O202608170001","status":"待支付","totalAmount":9900,"createdAt":"2026-08-17T10:00:00+08:00","items":[{"itemName":"蓝牙耳机","quantity":1}]}
```

身份：必须存在当前登录用户；只能查询该用户归属的订单，不能通过参数切换用户。错误码：`UNAUTHORIZED`、`INVALID_ARGUMENT`、`FORBIDDEN`、`NOT_FOUND`、`TOOL_TIMEOUT`、`DOWNSTREAM_ERROR`。

## `queryPayStatus`（READ）

用途：查询当前登录用户订单的支付状态，不创建支付单、不扣款、不退款。

输入 JSON：

```json
{"orderId": "O202608170001"}
```

JSON Schema：

```json
{"type":"object","additionalProperties":false,"required":["orderId"],"properties":{"orderId":{"type":"string","minLength":1,"maxLength":64}}}
```

输出 JSON：

```json
{"orderId":"O202608170001","payStatus":"未支付","paidAmount":0,"paidAt":null}
```

身份：必须存在当前登录用户，且订单必须属于该用户。错误码：`UNAUTHORIZED`、`INVALID_ARGUMENT`、`FORBIDDEN`、`NOT_FOUND`、`TOOL_TIMEOUT`、`DOWNSTREAM_ERROR`。
