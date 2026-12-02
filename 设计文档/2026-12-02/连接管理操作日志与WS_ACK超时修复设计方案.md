# 连接管理操作日志、保活日志去重与 WebSocket ACK 超时修复设计方案

- **日期**：2026-12-02
- **适用项目**：`XianYuAssistant`（Java / Spring Boot 后端 + Vue 3 / TypeScript 前端）
- **关联文档**：`设计文档/2026-12-02/自动发货图片与自动确认发货修复设计方案.md`

---

## 0. 开工前确认清单

| 编号 | 事项 | 当前默认决策 | 负责人 | 被阻断的 Step |
| :--- | :--- | :--- | :--- | :--- |
| C-01 | `ACK_TIMEOUT` 时文本发货模式（`deliveryMode=1`）是否仍保持“不自动重发、转人工核对”，仅修正误导性文案 | `[DECISION]` **保持不自动重发，仅区分模式文案**：避免服务端已送达却因网络抖动重复骚扰买家，同时去掉文本发货场景下的“不会重发卡密”误导文案 | 产品/用户 | 无阻断（Step 1.2 按默认决策落地） |
| C-02 | 保活定时任务每次成功时操作日志的保留粒度 | `[DECISION]` **单次保活只记 1 条日志**：由 `CookieRefreshServiceImpl.doCheckLoginStatusWithRetry` 统一记录（区分“Cookie已刷新”与“Cookie保活有效”），删除 `TokenRefreshServiceImpl.scheduledCookieKeepAlive` 中的重复日志写入 | 产品/用户 | 无阻断（Step 2.1 按默认决策落地） |

---

## 1. 背景目标

本次一并梳理并修复用户在线排查中暴露的两大类问题：

1. **WebSocket 发货 `ACK 超时` 假失败与误导文案**：
   - 订单 `5127967117020005201`（文本发货）在下单后 2 秒内即标记失败，失败原因为 `发货 ACK 超时，需人工核对；系统不会重发卡密`。
   - 需修复 `pendingResponses` ACK 回调链路断裂导致的必现超时缺陷，并按发货模式区分超时提示文案。
2. **连接管理页面「操作日志」显示异常与保活日志冗余**：
   - 前端连接管理页所有日志时间均显示 `Invalid Date`；
   - 连接管理页操作状态枚举与后端不一致，失败日志会显示为“未知”、部分成功会误显示为“失败”；
   - Cookie 保活逻辑本身已完成优化且运行稳定，但每次保活会并发写入 2 条重复日志（`Cookie自动刷新成功` + `hasLogin保活成功`），造成界面观感混乱。

---

## 2. 代码现状、真实调用链与根因分析

### 2.1 问题一（P0）：WebSocket 发货 `ACK 超时` 真实根因

- `[FACT]` **真实调用链**：
  1. `AutoDeliveryServiceImpl.executeDeliveryLocked` → `WebSocketServiceImpl.sendMessageAwaitAck` → `XianyuWebSocketClient.sendMessageAwaitAck`：生成 `mid`，将 `CompletableFuture<Integer>` 放入 `pendingResponses`，发送帧并 `future.get(10, TimeUnit.SECONDS)`。
  2. 服务端返回无 `lwp`、带 `code=200` 与 `headers.mid` 的响应帧 → `XianyuWebSocketClient.handleMessage` → `DefaultWebSocketMessageHandler.handleMessage` → `WebSocketMessageRouter.route` → `WebSocketMessageRouter.handleResponseMessage`。
  3. `WebSocketMessageRouter` 中注入字段为：
     ```java
     @Lazy
     @Autowired
     private WebSocketService webSocketService;
     ```
  4. `WebSocketMessageRouter.handleResponseMessage`（第 153–158 行）尝试强转并回调：
     ```java
     try {
         ...
         ((com.feijimiao.xianyuassistant.service.impl.WebSocketServiceImpl) webSocketService)
             .completePendingResponse(accountIdLong, mid.toString(), codeValue);
     } catch (Exception e) {
         log.debug("完成pendingResponse失败: {}", e.getMessage());
     }
     ```
- `[FACT]` **根因**：
  1. `WebSocketService` 接口中**未声明** `completePendingResponse(Long accountId, String mid, int code)`；
  2. Spring 为 `@Lazy @Autowired private WebSocketService` 注入的是实现 `WebSocketService` 接口的代理对象，强转为 `(WebSocketServiceImpl)` 在运行时抛出 `ClassCastException`；
  3. 该异常被 `catch (Exception e)` 以 `log.debug(...)` 静默吞掉（默认 `INFO` 级别完全无日志），导致 `pendingResponses` 永远不会被 `complete`，**所有 `sendMessageAwaitAck` / `sendImageMessageAwaitAck` 调用都会等待满 10 秒后必然返回 `WsSendStatus.ACK_TIMEOUT`**（即便服务端实际上已成功发出消息并返回 `code=200`）；
  4. 此外，`XianyuWebSocketClient.handleMessage` 在 `code == 401` 分支直接 `return`，未通知 `pendingResponses` 快速失败。
- `[FACT]` **为什么文本发货却提示“系统不会重发卡密”**：
  - `AutoDeliveryServiceImpl.executeDeliveryLocked`、`AutoDeliveryServiceImpl.manualDelivery` 和 `OrderReconciliationServiceImpl.recordUncertainWsSend` 对所有 `ACK_TIMEOUT` 场景硬编码了同一句提示 `"发货 ACK 超时，需人工核对；系统不会重发卡密"`，未区分 `deliveryMode == 1`（文本）与 `deliveryMode == 2`（卡密）。

### 2.2 问题二（P1）：连接管理「操作日志」`Invalid Date` 与状态错位

- `[FACT]` **时间显示 `Invalid Date` 根因**：
  1. `JacksonConfig.jacksonCustomizer` 全局将 `Long.class` 和 `Long.TYPE` 配置为 `ToStringSerializer.instance`；
  2. `XianyuOperationLog.createTime`（以及连接状态中的 `tokenExpireTime`）类型为 `Long`（毫秒时间戳），序列化为 JSON 后变成**数字字符串**（如 `"1796191000000"`）；
  3. JavaScript 中 `new Date("1796191000000")` 必然返回 `Invalid Date`（必须先 `Number(timestamp)`）；
  4. 独立操作日志页 `vue-code/src/views/operation-log/useOperationLog.ts` 的 `formatTime` 已做 `Number(timestamp)` 转换，因此正常；但连接管理模块下 6 处 `formatTimestamp` 均直接 `new Date(timestamp)`，导致全部显示 `Invalid Date`：
     - `vue-code/src/views/connection/components/ConnectionDetail.vue`
     - `vue-code/src/views/connection/ConnectionDetail.vue`
     - `vue-code/src/views/connection/components/CredentialModal.vue`
     - `vue-code/src/views/connection/components/MobileCredentialModal.vue`
     - `vue-code/src/views/connection/components/ConnectionDetailDialog.vue`
     - `vue-code/src/views/connection/useConnectionManager.ts`
- `[FACT]` **操作状态映射错位根因**：
  - 后端 `OperationConstants.Status` 定义为：`SUCCESS = 1`、`FAIL = 0`、`PARTIAL = 2`（与独立页 `useOperationLog.ts` 一致）；
  - 连接管理组件 `ConnectionDetail.vue` 与 `components/ConnectionDetail.vue` 的 `getOperationStatusText` / `getOperationStatusColor` 却写成了 `{ 1: '成功', 2: '失败', 3: '部分成功' }`，导致后端失败（`0`）显示为“未知”、部分成功（`2`）误显示为“失败”。

### 2.3 问题三（P2）：保活机制核查与重复日志原因

- `[FACT]` **保活逻辑现状评估（已优化、架构合理稳定）**：
  - **Cookie 保活 + `_m_h5_tk` 刷新**：`TokenRefreshServiceImpl.scheduledCookieKeepAlive` 已将原竞争的两个定时任务合并为单一串联任务（15–20 分钟随机间隔，多账号错峰 5–15 秒）：先执行 `hasLogin` 保活（`SessionCookieJar` 自动吸收 `Set-Cookie` 持久化 + 账号级 `synchronized` 锁 + `AccountRiskGuardService` 风控保护 + `AccountMtopPacer` 限速）→ 成功后再用最新 Cookie 刷新 `_m_h5_tk` → `hasLogin` 失败再走浏览器兜底刷新（Patchright 优先、Java Playwright 回退，30 分钟冷却）。
  - **WebSocket 连接保活**：`WebSocketServiceImpl` 具备 15 秒 ±2 秒抖动心跳 + 5 秒超时检测、1 小时主动刷新 Token 重连、指数退避重连（5s→60s）、`TokenRefreshServiceImpl.scheduledRefreshWebSocketToken` 每分钟检查过期兜底。
- `[FACT]` **为何出现成对重复日志（`Cookie自动刷新成功` + `hasLogin保活成功`）**：
  - `TokenRefreshServiceImpl.scheduledCookieKeepAlive` 调用 `cookieRefreshService.checkLoginStatus(account.getId())`（内部 `logOperation=true` 写入 `"Cookie自动刷新成功"`）；
  - 紧接着 `scheduledCookieKeepAlive` 收到 `loginOk == true` 后，自己又调用 `operationLogService.log(...)` 写入 `"hasLogin保活成功"`；
  - 两条日志均通过 `@Async` 异步落库，毫秒级并发写入导致排序交替出现。

---

## 3. 架构设计及关键取舍

1. **WebSocket ACK 回调采用「客户端直达 + 接口契约修复」双保险**：
   - `[DECISION]` 在 `XianyuWebSocketClient.handleMessage` 收到任意响应帧（`lwp == null && code != null && headers.mid != null`）时，**第一时间在客户端实例内直接调用 `completePendingResponse(mid, codeValue)`**（早于 401 提前 `return` 与 `messageHandler` 分发），彻底消除跨 Bean / Spring 代理延迟与异常；
   - `[DECISION]` 同时在 `WebSocketService` 接口中补齐 `completePendingResponse(Long accountId, String mid, int code)`，移除 `WebSocketMessageRouter` 中的 `(WebSocketServiceImpl)` 强转并将异常日志升级为 `warn`，防止遗留调用点再次触发 `ClassCastException`（`pendingResponses.remove(mid)` 天然幂等，重复调用安全）。
2. **前端时间戳解析统一抽公共纯函数**：
   - `[DECISION]` 在 `vue-code/src/utils/time.ts`（或复用现有 `vue-code/src/utils/index.ts`）统一提供 `parseTimestampMs(timestamp?: number | string | null): number | null` 与 `formatTimestamp(timestamp?: number | string | null, emptyText = '未设置'): string`，兼容数字、纯数字字符串（毫秒/秒）、ISO 字符串，供连接管理全部 6 处组件复用，并同步修正 `isTokenExpired` 使用 `parseTimestampMs`。
3. **操作日志状态映射统一对齐后端 `OperationConstants.Status`**：
   - `[DECISION]` 连接管理页统一使用 `0=失败（#FF453A）、1=成功（#30D158）、2=部分成功（#FF9F0A）`。
4. **保活日志去重与语义精准化**：
   - `[DECISION]` 删除 `TokenRefreshServiceImpl.scheduledCookieKeepAlive` 中重复的 `"hasLogin保活成功"` 日志写入；在 `CookieRefreshServiceImpl.doCheckLoginStatusWithRetry` 中区分 `cookieChanged`：有更新时记 `"Cookie自动刷新成功"`，无变化时记 `"Cookie保活检查有效"`，每次保活仅产生 1 条准确日志。

---

## 4. 数据库和接口契约

- **数据库变更**：无任何表结构变更、无迁移 SQL。
- **HTTP 接口变更**：无对外请求/响应字段增删；`XianyuOperationLog.createTime` 与 `tokenExpireTime` 仍保持全局 `JacksonConfig` 序列化（避免影响长整型 ID 精度），由前端统一安全解析。
- **Java 内部接口变更**：`WebSocketService` 新增 `void completePendingResponse(Long accountId, String mid, int code);`（`WebSocketServiceImpl` 已有完全一致的 `public` 实现，仅需加 `@Override`）。

---

## 5. 状态机与异常设计

- **WebSocket 发送与 ACK 状态流转**：
  - `sendMessageAwaitAck` / `sendImageMessageAwaitAck` 写入 `pendingResponses.put(mid, future)` → 收到同 `mid` 响应帧 →
    - `code == 200` → `WsSendStatus.ACK_OK`；
    - `code != 200`（含 `401`、`500` 等）→ 立即唤醒并返回 `WsSendStatus.ACK_FAIL`（不再傻等 10 秒超时）；
    - 10 秒内确无响应 → `WsSendStatus.ACK_TIMEOUT`；
    - 连接断开（`onClose`）→ `completeExceptionally` → `WsSendStatus.ACK_FAIL`；
    - `finally` 块始终按 `(mid, future)` 清理 `pendingResponses`。
- **文本 vs 卡密超时文案与行为**：
  - `deliveryMode == 2`（卡密）：记录 `uncertain_ws_send`，失败原因 `"卡密发货 ACK 超时，需人工核对；系统不会重发卡密"`；
  - `deliveryMode != 2`（文本等）：记录 `uncertain_ws_send`，失败原因 `"发货消息 ACK 超时，需人工核对是否已送达；系统已暂停自动重发"`。

---

## 6. 影响范围

- **后端（5 个文件）**：
  - `src/main/java/com/feijimiao/xianyuassistant/service/WebSocketService.java`
  - `src/main/java/com/feijimiao/xianyuassistant/service/impl/WebSocketServiceImpl.java`
  - `src/main/java/com/feijimiao/xianyuassistant/websocket/XianyuWebSocketClient.java`
  - `src/main/java/com/feijimiao/xianyuassistant/websocket/WebSocketMessageRouter.java`
  - `src/main/java/com/feijimiao/xianyuassistant/service/impl/AutoDeliveryServiceImpl.java`
  - `src/main/java/com/feijimiao/xianyuassistant/service/impl/OrderReconciliationServiceImpl.java`
  - `src/main/java/com/feijimiao/xianyuassistant/service/impl/CookieRefreshServiceImpl.java`
  - `src/main/java/com/feijimiao/xianyuassistant/service/impl/TokenRefreshServiceImpl.java`
- **前端（7 个文件）**：
  - `vue-code/src/utils/index.ts`（或新增 `vue-code/src/utils/time.ts` 并在 `index.ts` 导出）
  - `vue-code/src/views/connection/ConnectionDetail.vue`
  - `vue-code/src/views/connection/components/ConnectionDetail.vue`
  - `vue-code/src/views/connection/components/CredentialModal.vue`
  - `vue-code/src/views/connection/components/MobileCredentialModal.vue`
  - `vue-code/src/views/connection/components/ConnectionDetailDialog.vue`
  - `vue-code/src/views/connection/useConnectionManager.ts`
- **禁止修改范围**：
  - 严禁修改 `JacksonConfig.java`（避免破坏全局 `Long` ID 防精度丢失）；
  - 严禁修改数据库 Schema 与历史数据；
  - 严禁改动既有测试用例断言。

---

## 7. 分阶段实施计划

### Stage 1：修复 WebSocket ACK 回调断裂与超时提示文案（P0）

#### Step 1.1：修复 `XianyuWebSocketClient` 与 `WebSocketMessageRouter` 的 ACK 响应回调

1. **目标**：彻底消除 `@Lazy` 代理强转 `ClassCastException` 导致的 `ACK_TIMEOUT`，实现客户端收包即刻唤醒 `pendingResponses`。
2. **前置条件**：无。
3. **允许修改文件**：
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/src/main/java/com/feijimiao/xianyuassistant/service/WebSocketService.java`
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/src/main/java/com/feijimiao/xianyuassistant/service/impl/WebSocketServiceImpl.java`
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/src/main/java/com/feijimiao/xianyuassistant/websocket/XianyuWebSocketClient.java`
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/src/main/java/com/feijimiao/xianyuassistant/websocket/WebSocketMessageRouter.java`
4. **方法签名**：
   - `WebSocketService` 新增：`void completePendingResponse(Long accountId, String mid, int code);`
   - `WebSocketServiceImpl.completePendingResponse` 添加 `@Override`
   - `XianyuWebSocketClient` 新增私有辅助方法：`private void tryCompletePendingResponse(Map<String, Object> messageData)`
5. **具体改动逻辑**：
   - `XianyuWebSocketClient.handleMessage`：
     - 在解析 `messageData` 成功后、处理 `401` / 心跳 / `messageHandler` 之前，调用 `tryCompletePendingResponse(messageData)`；
     - `tryCompletePendingResponse` 判断 `messageData.get("lwp") == null && messageData.get("code") != null`，提取 `headers.get("mid")` 与 `Integer.parseInt(code.toString())`，若 `mid` 非空则直接调用 `completePendingResponse(mid.toString(), codeValue)`。
   - `WebSocketMessageRouter.handleResponseMessage`：
     - 改前：`((com.feijimiao.xianyuassistant.service.impl.WebSocketServiceImpl) webSocketService).completePendingResponse(...)`，`catch` 仅 `log.debug`。
     - 改后：直接通过接口调用 `webSocketService.completePendingResponse(accountIdLong, mid.toString(), codeValue);`；`catch` 改为 `log.warn("完成pendingResponse失败: accountId={}, error={}", accountId, e.getMessage())`。
6. **边界、安全与幂等要求**：
   - `pendingResponses.remove(mid)` 保证 `XianyuWebSocketClient` 与 `WebSocketMessageRouter` 双重触发时只完成一次，完全幂等；
   - 非数字 `code` 或缺失 `headers` 时安全跳过，不中断消息处理循环；
   - 不在日志中输出敏感凭据。
7. **禁止修改范围**：不得修改 `sendMessageAwaitAck` / `sendImageMessageAwaitAck` 的请求帧结构与超时时间。
8. **验证方式与验收标准**：
   - 新增/补充单元测试：
     1. `XianyuWebSocketClientTest`：验证收到无 `lwp`、带 `code=200` 及 `headers.mid` 的响应 JSON 后，`sendMessageAwaitAck` 立即返回 `ACK_OK`；收到 `code=401` 或 `code=500` 时立即返回 `ACK_FAIL`（不等待超时）；
     2. `WebSocketMessageRouterTest`：使用基于 `WebSocketService` 接口的 JDK 动态代理（`Proxy.newProxyInstance` 或 Mockito Mock `WebSocketService`）注入 `WebSocketMessageRouter`，调用 `route` 传入 `code=200` 响应帧，验证成功调用 `webSocketService.completePendingResponse(accountId, mid, 200)` 且无 `ClassCastException`。
   - 执行 `./mvnw test`，全部通过。

#### Step 1.2：按发货模式区分 `ACK_TIMEOUT` 提示文案

1. **目标**：消除文本发货场景下出现“系统不会重发卡密”的误导提示。
2. **前置条件**：依赖 Step 1.1 完成。
3. **允许修改文件**：
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/src/main/java/com/feijimiao/xianyuassistant/service/impl/AutoDeliveryServiceImpl.java`
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/src/main/java/com/feijimiao/xianyuassistant/service/impl/OrderReconciliationServiceImpl.java`
4. **具体改动逻辑**：
   - `AutoDeliveryServiceImpl.executeDeliveryLocked`（`sendStatus == WsSendStatus.ACK_TIMEOUT` 分支）：
     - `deliveryMode == 2` 时：`failReason = "卡密发货 ACK 超时，需人工核对；系统不会重发卡密"`，传给 `recordUncertainWsSend` 的 `reason` 同步明确为卡密发货；
     - 其他模式（文本等）：`failReason = "发货消息 ACK 超时，需人工核对是否已送达；系统已暂停自动重发"`。
   - `AutoDeliveryServiceImpl.manualDelivery`（`sendStatus == WsSendStatus.ACK_TIMEOUT` 分支）：
     - 改为 `"手工发货 ACK 超时，需人工核对是否已送达"`。
   - `OrderReconciliationServiceImpl.recordUncertainWsSend`：
     - 邮件告警文案使用传入的 `safeReason(reason)`（为空时兜底 `"发货消息 ACK 超时，需人工核对是否已送达；系统已暂停自动重发"`），不再硬编码“不会重发卡密”。
5. **验证方式与验收标准**：
   - 在 `AutoDeliveryImageConfirmFlowTest` 中补充断言：文本发货（`deliveryMode=1`）遇 `ACK_TIMEOUT` 时 `failReason` 不包含“卡密”；卡密发货（`deliveryMode=2`）遇 `ACK_TIMEOUT` 时包含“系统不会重发卡密”。
   - 执行 `./mvnw test`，全部通过。

---

### Stage 2：保活日志去重与前端连接管理操作日志修复（P1/P2）

#### Step 2.1：消除 Cookie 保活重复操作日志

1. **目标**：每次定期保活只产生 1 条准确的操作日志，区分“实际刷新了 Cookie”与“仅保活校验有效”。
2. **前置条件**：无（可紧随 Stage 1 执行）。
3. **允许修改文件**：
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/src/main/java/com/feijimiao/xianyuassistant/service/impl/CookieRefreshServiceImpl.java`
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/src/main/java/com/feijimiao/xianyuassistant/service/impl/TokenRefreshServiceImpl.java`
4. **具体改动逻辑**：
   - `CookieRefreshServiceImpl.doCheckLoginStatusWithRetry`：
     - 当 `logOperation == true` 且 `hasLogin` 成功时：
       - 若 `cookieChanged == true`，记录 `"Cookie自动刷新成功"`；
       - 若 `cookieChanged == false`，记录 `"Cookie保活检查有效"`（不再笼统写“Cookie自动刷新成功”）。
   - `TokenRefreshServiceImpl.scheduledCookieKeepAlive`：
     - 删除调用 `cookieRefreshService.checkLoginStatus(account.getId())` 后紧跟着的那段重复 `operationLogService.log(..., "hasLogin保活成功", ...)`（保留 `log.debug`）。
5. **边界与幂等要求**：
   - 不改变 `hasLogin` → 刷新 `_m_h5_tk` → 浏览器兜底的原有执行顺序、并发锁与风控检查。
6. **验证方式与验收标准**：
   - 新增/补充单测验证 `scheduledCookieKeepAlive` 对单个账号成功保活一次时，`operationLogService.log` 仅在 `CookieRefreshServiceImpl` 侧记录 1 条，不再重复写 `"hasLogin保活成功"`；
   - 执行 `./mvnw test`，全部通过。

#### Step 2.2：修复前端连接管理 `Invalid Date` 与操作状态映射错位

1. **目标**：彻底修复连接管理页及凭证弹窗的 `Invalid Date` 显示问题，并将操作日志状态枚举与后端对齐。
2. **前置条件**：无。
3. **允许修改文件**：
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/vue-code/src/utils/index.ts`（或新增 `vue-code/src/utils/time.ts` 并在 `index.ts` 导出）
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/vue-code/src/views/connection/ConnectionDetail.vue`
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/vue-code/src/views/connection/components/ConnectionDetail.vue`
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/vue-code/src/views/connection/components/CredentialModal.vue`
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/vue-code/src/views/connection/components/MobileCredentialModal.vue`
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/vue-code/src/views/connection/components/ConnectionDetailDialog.vue`
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/vue-code/src/views/connection/useConnectionManager.ts`
4. **具体改动逻辑**：
   - 新增统一时间工具函数：
     - `parseTimestampMs(timestamp?: number | string | null): number | null`：
       - 空值返回 `null`；
       - 若为数字或纯数字字符串（`/^\d+$/`），转为 `Number`（若长度 `<= 10` 视为秒级时间戳乘以 `1000`）；
       - 否则尝试 `new Date(timestamp).getTime()`，`NaN` 返回 `null`。
     - `formatTimestamp(timestamp?: number | string | null, emptyText = '未设置'): string`：
       - 基于 `parseTimestampMs` 解析后格式化为 `YYYY-MM-DD HH:mm:ss`（`zh-CN` 两位补零并将 `/` 替换为 `-`），解析失败返回 `emptyText`（绝不输出 `Invalid Date`）。
   - 将上述 6 个连接管理文件中的本地 `formatTimestamp` 替换为公共 `formatTimestamp`，并将 `isTokenExpired` 改为基于 `parseTimestampMs(timestamp)` 比较。
   - 修正 `ConnectionDetail.vue` 与 `components/ConnectionDetail.vue` 中的状态映射：
     - 改前：`{ 1: '成功', 2: '失败', 3: '部分成功' }`，颜色 `1=绿, 2=红, 3=橙`；
     - 改后：`{ 0: '失败', 1: '成功', 2: '部分成功' }`，颜色 `0=#FF453A, 1=#30D158, 2=#FF9F0A`（与后端 `OperationConstants.Status` 及 `useOperationLog.ts` 完全一致）。
5. **验证方式与验收标准**：
   - 执行 `cd vue-code && npm run build`，`vue-tsc --build` 与 Vite 打包均 0 错误，刷新 `src/main/resources/static` 产物；
   - 手动核对连接管理页操作日志时间显示为 `YYYY-MM-DD HH:mm:ss`（不再出现 `Invalid Date`），凭证弹窗过期时间正常显示，失败状态显示红色“失败”。

---

## 8. 安全设计与高频缺陷自检

1. **认证与防越权**：本次不新增接口，所有 WebSocket 回调与操作日志读写均严格绑定 `accountId`。
2. **输入校验与防注入**：前端 `parseTimestampMs` 对非法日期字符串兜底返回 `null`，避免 `Invalid Date` 或 `NaN` 透出。
3. **并发与幂等**：`pendingResponses.remove(mid)` 为原子操作，`XianyuWebSocketClient` 与 `WebSocketMessageRouter` 双路径调用完全幂等；`CookieRefreshServiceImpl` 保持账号级 `synchronized` 锁不变。
4. **敏感信息保护**：所有新增/调整的日志均不打印 Cookie、Token 或消息正文。
5. **回滚可行性**：无数据库表结构变更，直接 `git revert` 对应代码并重新构建即可完整回滚。

---

## 9. 验收标准与生效方式

- **后端验收**：`./mvnw test` 全部通过（含新增的 `XianyuWebSocketClient` ACK 回调测试、`WebSocketMessageRouter` 接口代理测试、`AutoDeliveryServiceImpl` 分模式超时文案测试、保活日志去重测试）。
- **前端验收**：`cd vue-code && npm run build` 成功退出码 `0`。
- **生效方式**：本方案涉及后端 Java 代码及打包进 `src/main/resources/static` 的前端产物，完成后必须**重启后端 Spring Boot 服务**方可生效。
