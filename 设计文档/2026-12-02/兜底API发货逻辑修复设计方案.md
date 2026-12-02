# 兜底 API 发货逻辑修复设计方案

- **日期**：2026-12-02
- **适用项目**：`XianYuAssistant`（Java / Spring Boot 后端）
- **文档定位**：本任务的唯一正式设计文档（面向实施模型直接按 Step 执行，禁止擅自扩大修改范围）
- **事实标记约定**：
  - `[FACT]` 已通过当前仓库源码核实的事实
  - `[DECISION]` 已确定的设计决策
  - `[ASSUMPTION]` 待核实的外部平台行为假设
  - `[BLOCKED]` 阻断项（当前无阻断项）

---

## 0. 开工前确认清单

| 编号 | 事项 | 当前状态 / 默认决策 | 负责人 | 影响范围 | 阻断 Step |
| :--- | :--- | :--- | :--- | :--- | :--- |
| C-01 | 闲鱼虚拟发货 API（`mtop.taobao.idle.logistics.merchant.consign.dummy`）200 字与 3 张图截断策略 | `[FACT]` 200 字截断为闲鱼平台硬限制（用户已确认）。`[DECISION]` 保留截断逻辑，但截断时升级为 `WARN` 日志并向外部调用方透出 `truncated=true`，定时兜底触发截断时发送邮件提醒人工核对/补发 | 用户（已确认） | `OrderServiceImpl`、`ApiDeliveryScheduler` | **无阻断** |
| C-02 | `ApiDeliveryScheduler` 对已失败订单（`state = -1`）的处理策略 | `[DECISION]` 定时兜底跳过 `state == -1` 的订单，防止卡密缺货或接口报错时每 30~55 秒无限死循环重试；人工修复后可通过前端「重新发货」或手动兜底触发 | 开发自检 | `ApiDeliveryScheduler` | **无阻断** |
| C-03 | WS 断线期间新产生的拼一刀订单在 `NOT_SHIP` 列表中的字段表现 | `[ASSUMPTION]` 尚未抓包确认 `mtop.taobao.idle.trade.merchant.sold.get` 是否返回未刀成订单及具体字段名。`[DECISION]` 本次不猜测未证实的 MTOP 字段，保留现有基于本地 `is_bargain` + `bargain_stage` 的 `isBargainNotReadyForDelivery` 拦截 | 产品 / 后续抓包 | `ApiDeliveryScheduler`、`PendingOrderPollService` | **无阻断** |

> **确认结论**：当前**无阻断项**，可直接按 Stage 1 → Stage 2 顺序开工。

---

## 1. 背景与目标

### 1.1 背景
`[FACT]` 当前项目存在三条通过闲鱼虚拟发货 API（`mtop.taobao.idle.logistics.merchant.consign.dummy`）完成兜底发货的入口：
1. **事件触发断线降级**：`AutoDeliveryServiceImpl.executeDeliveryLocked` 在 `!wsConnected` 时调用 `orderService.consignDummyDelivery(...)`。
2. **定时轮询兜底**：`ApiDeliveryScheduler.scheduledApiDelivery` → `pollAndDeliver` 在 WS 未连接时轮询待发货订单，调用 `orderService.consignDummyDeliveryWithConfig(...)`。
3. **手动兜底 / 单笔凭证发货**：
   - `OrderController.deliverPendingOrders` → `PendingOrderPollService.deliverPendingOrders` → `orderService.consignDummyDeliveryWithConfig(...)`（`itemId` 为空时甚至直接调 `consignDummyDelivery(..., null, null)`）。
   - `OrderController.consignDummyDelivery` → `orderService.consignDummyDeliveryWithConfig(...)`。

### 1.2 目标
1. 补齐 `consignDummyDeliveryWithConfig` 缺失的 **SKU 匹配**与 **多件购买（`buyNum > 1`）循环取卡/拼接**能力，与 `AutoDeliveryServiceImpl` 对齐。
2. 消除定时兜底与手动兜底成功后把真实发货内容覆盖成 `"凭证发货"` 的数据破坏 Bug。
3. 补齐定时兜底失败时的 `state = -1`、`fail_reason` 落库与失败邮件告警，彻底阻断每 30~55 秒的死循环重试。
4. 修复手动兜底 `PendingOrderPollService.deliverPendingOrders` 跳过自动发货开关校验及 `itemId` 为空时误发空内容的问题。
5. 保留闲鱼 200 字截断硬限制的同时，增加截断可观测性（`WARN` 日志 + 邮件告警），避免多件卡密或长文本被静默截断无人察觉。

---

## 2. 代码现状与真实调用链

### 2.1 真实调用链 `[FACT]`
- **定时兜底**：
  `ApiDeliveryScheduler.scheduledApiDelivery()`（`@Scheduled(fixedDelay = 5_000L, initialDelay = 60_000L)`）
  → 遍历所有 `status == 1` 账号
  → 若 `!webSocketService.isConnected(accountId)`，调用 `pollAndDeliver(accountId)`
  → `orderService.queryPendingOrders(accountId)`（`mtop.taobao.idle.trade.merchant.sold.get`, `queryCode=NOT_SHIP`）
  → `pendingOrderPollService.syncOrdersToDb(accountId, pendingOrders)`
  → 过滤 `xianyuAutoDeliveryOn == 1` 商品与非 `state == 1` / 非 `uncertain_ws_send` / 非拼一刀未就绪订单
  → `Thread.sleep(20~30s)`
  → 加 `OrderDeliveryLockRegistry.acquire(accountId, orderId)`
  → `orderService.consignDummyDeliveryWithConfig(accountId, itemId, orderId)`
  → `orderMapper.updateStateAndContent(latest.getId(), 1, "凭证发货")`（**覆盖真实内容**）
  → 无论 WS 是否连接，外层循环末尾均执行 `staggerAccounts()`（**白睡 2~5s**）。
- **手动批量兜底**：
  `POST /api/order/deliverPendingOrders` → `OrderController.deliverPendingOrders` → `PendingOrderPollService.deliverPendingOrders(accountId)`
  → `orderService.queryPendingOrders(accountId)`
  → **未检查 `xianyuAutoDeliveryOn == 1`**、**未先 `syncOrdersToDb`**
  → 加 `OrderDeliveryLockRegistry.acquire(accountId, orderId)`
  → `itemId` 非空则调 `orderService.consignDummyDeliveryWithConfig(accountId, itemId, orderId)`；否则调 `orderService.consignDummyDelivery(accountId, orderId, null, null)`（**发空内容**）
  → `orderMapper.updateStateAndContent(existing.getId(), 1, "凭证发货")`（**覆盖真实内容**）。
- **单笔手动凭证发货**：
  `POST /api/order/consignDummyDelivery` → `OrderController.consignDummyDelivery` → `orderService.consignDummyDeliveryWithConfig(accountId, xyGoodsId, orderId)`（**未加 `OrderDeliveryLockRegistry` 锁、未检查 `state == 1` 与 `hasUncertainWsSend`**）。
- **共享实现**：
  `OrderServiceImpl.consignDummyDeliveryWithConfig(accountId, xyGoodsId, orderId)`
  → 直接按 `skuId = null` 查 `XianyuGoodsAutoDeliveryConfig`（**未调用 `OrderDetailFetcher` 解析真实 `skuId` 与 `buyNum`**）
  → 仅调用 1 次 `deliveryStrategyResolver.resolve(deliveryMode, ctx)`（**忽略 `buyNum > 1`**）
  → 调用 `consignDummyDelivery(accountId, orderId, content, imageUrls)`（200 字 / 3 张图截断）
  → 成功时写 `state = 1, content = content, confirm_state = 1`；失败时返回 `null` 或抛 `BusinessException`（**不写 `state = -1` / `fail_reason`**）。

---

## 3. 问题根因清单 `[FACT]`

| 编号 | 缺陷现象 | 根因位置（类 / 方法） | 严重程度 |
| :--- | :--- | :--- | :--- |
| B-01 | 多规格商品走兜底 API 永远只取默认无 SKU 配置，发错货 | `OrderServiceImpl.consignDummyDeliveryWithConfig` 传 `skuId = null`，未调用 `OrderDetailFetcher` | **高** |
| B-02 | 买家拍多件（`buyNum > 1`）时，兜底 API 只发 1 份卡密/文本 | `OrderServiceImpl.consignDummyDeliveryWithConfig` 只调用 1 次 `deliveryStrategyResolver.resolve` | **高** |
| B-03 | 发货成功后，订单记录里的真实卡密/文本被覆盖成 `"凭证发货"` | `ApiDeliveryScheduler.pollAndDeliver` 与 `PendingOrderPollService.deliverPendingOrders` 在成功后重复调用 `orderMapper.updateStateAndContent(..., 1, "凭证发货")` | **高** |
| B-04 | 定时兜底失败后不落库 `state = -1`、不发告警邮件，每 30~55 秒无限重试同一单 | `ApiDeliveryScheduler.pollAndDeliver` 未处理失败态且未过滤 `state == -1`；`consignDummyDeliveryWithConfig` 无配置时抛 `BusinessException` | **高** |
| B-05 | 手动批量兜底不检查商品是否开启自动发货，且 `itemId` 为空时直接发空文本 | `PendingOrderPollService.deliverPendingOrders` 缺少 `xianyuAutoDeliveryOn == 1` 过滤与 `itemId` 非空校验 | **高** |
| B-06 | 单笔手动凭证发货接口未加订单并发锁、未防重复发卡与 `uncertain_ws_send` 拦截 | `OrderController.consignDummyDelivery` 直调 `consignDummyDeliveryWithConfig`，缺少锁与幂等检查 | **中** |
| B-07 | 200 字平台截断静默发生，多件卡密或长文本被截断后无人知晓 | `OrderServiceImpl.consignDummyDelivery` 仅 `log.info`，调用方无法感知是否截断 | **中** |
| B-08 | 定时轮询对 WS 已连接的账号也执行 `staggerAccounts()`，造成无意义单线程阻塞 | `ApiDeliveryScheduler.scheduledApiDelivery` 将 `staggerAccounts()` 放在 `if (!webSocketService.isConnected(accountId))` 外 | **低** |

---

## 4. 架构设计及取舍 `[DECISION]`

### 4.1 为什么增强 `OrderServiceImpl` 而不是直接让轮询调用 `AutoDeliveryServiceImpl.executeDelivery`？
- **取舍对比**：
  - 方案 A：让 `ApiDeliveryScheduler` 和 `PendingOrderPollService` 统一调用 `AutoDeliveryServiceImpl.executeDelivery`。
    - 缺点：`PendingOrderPollService` 和 `OrderController.consignDummyDelivery` 在 **WS 已连接时** 也明确要求走**虚拟发货 API**，而 `AutoDeliveryServiceImpl.executeDelivery` 在 WS 已连接时会走 WS 聊天发消息；此外 `AutoDeliveryService` 已依赖 `OrderService`，双向注入易引入循环依赖与测试复杂度。
  - **方案 B（采用）**：收口并加固 `OrderServiceImpl.consignDummyDeliveryWithConfigDetailed(...)`，复用无环依赖的 `OrderDetailFetcher`、`DeliveryStrategyResolver`、`OrderDeliveryLockRegistry`、`OrderReconciliationService`；保留旧方法 `consignDummyDeliveryWithConfig` 签名并委托给新方法以保证 100% 向后兼容。
- **循环依赖核查** `[FACT]`：
  - `OrderDetailFetcher` 仅依赖 `AccountService`、`XianyuApiCallUtils`、`SkuResolver`，**不依赖 `OrderService`**，注入到 `OrderServiceImpl` 无循环依赖。
  - `OrderReconciliationServiceImpl` 依赖 `OrderService`！因此 `OrderServiceImpl` 若注入 `OrderReconciliationService`，**必须加 `@Lazy`** 或由调用方传入/延迟注入，避免 Spring 启动期循环依赖（Step 1.1 中明确要求对 `OrderReconciliationService` 使用 `@Lazy @Autowired`）。

### 4.2 200 字截断处理策略 `[DECISION]`
- 闲鱼 `mtop.taobao.idle.logistics.merchant.consign.dummy` 限制 `tradeText <= 200` 字符、`picList <= 3` 张，**必须保留截断**以防平台拒单。
- `consignDummyDeliveryWithConfigDetailed` 在调用 `consignDummyDelivery` 前判断 `content.length() > 200`，若超长：
  1. 打 `WARN` 日志记录原始长度与截断后长度（脱敏，不打印卡密明文）；
  2. 在 `xianyu_goods_order.content` 中保存**完整已分配内容**（便于卖家在订单列表查看完整卡密进行补发），并在返回的 `ConsignDeliveryResult` 中标记 `truncated = true`、`originalLength`；
  3. `ApiDeliveryScheduler` 收到 `success == true && truncated == true` 时，通过 `emailNotifyService.sendAutoDeliveryFailEmail(null, itemId, orderId, "虚拟发货成功但内容超过闲鱼200字限制已截断，请登录后台查看完整内容并联系买家补发")` 发出人工核对提醒。

---

## 5. 数据库与接口契约

### 5.1 数据库变更
- **无任何表结构变更、无 DDL / SQL 迁移** `[DECISION]`。复用现有 `xianyu_goods_order` 表字段：`state`（`0` 待发货、`1` 已发货、`-1` 发货失败）、`content`、`fail_reason`、`confirm_state`、`sku_name`、`buy_num`、`is_bargain`、`bargain_stage`。

### 5.2 新增内部结果模型（`OrderService.ConsignDeliveryResult`）
在 `OrderService` 接口中新增静态不可变结果类 `ConsignDeliveryResult`：

| 字段名 | 类型 | 必填 | 含义 |
| :--- | :--- | :--- | :--- |
| `success` | `boolean` | 是 | 是否发货成功（含 `ORDER_ALREADY_DELIVERY` / 已发货幂等命中） |
| `skipped` | `boolean` | 是 | 是否因已发货/待人工核对/拼一刀未就绪而安全跳过（不计入成功发货数，也不发失败告警） |
| `message` | `String` | 否 | 成功文案（如 `"虚拟发货成功"` / `"虚拟发货成功(已发货)"`） |
| `content` | `String` | 否 | 实际生成的完整发货内容 |
| `failReason` | `String` | 否 | 失败或跳过原因（失败时必非空） |
| `truncated` | `boolean` | 是 | `content.length() > 200` 触发闲鱼 200 字截断时为 `true` |

### 5.3 对外 HTTP 接口契约
- `POST /api/order/deliverPendingOrders`：请求体 `{ xianyuAccountId: Long }`、响应 `ResultObject<Integer>`（成功发货笔数），**字段不变**。
- `POST /api/order/consignDummyDelivery`：请求体 `{ xianyuAccountId: Long, xyGoodsId: String, orderId: String }`、响应 `ResultObject<String>`，**字段不变**；失败时 `msg` 返回精确 `failReason`（不再笼统返回 `"凭证发货失败"` 或抛 `BusinessException` 栈）。

---

## 6. 状态机与异常设计

### 6.1 订单 `state` 与 `confirm_state` 流转
| 前置状态 | 触发动作 | 正常结果 | 异常/失败结果 |
| :--- | :--- | :--- | :--- |
| `null` / `state = 0` | `consignDummyDeliveryWithConfigDetailed` | `state = 1`, `confirm_state = 1`, `content = 完整内容`, `fail_reason = NULL` | `state = -1`, `fail_reason = 具体原因`（若卡密已扣出则保留已扣 `content`，不清空） |
| `state = 1` | 任意兜底入口 | `skipped = true`，直接返回，绝不重复扣卡密或重调 API | — |
| `state = -1` | `ApiDeliveryScheduler`（定时） | 跳过，不再自动死循环重试 | — |
| `state = -1` | 手动兜底 / 单笔凭证发货 | 允许人工重发（仍受 `uncertain_ws_send` 与拼一刀阶段拦截） | 失败更新最新 `fail_reason` |
| `hasUncertainWsSend == true` | 任意兜底入口 | `skipped = true`，严禁重发（防卡密双发） | — |
| `isBargain == 1` 且 `bargainStage ∉ {free_shipping_succeeded, ready}` | 任意兜底入口 | `skipped = true`，等待免拼/刀成 | — |

### 6.2 异常边界
- **拉取订单详情失败**（`orderDetailFetcher.fetch(...) == null`）：落库 `state = -1`, `fail_reason = "获取订单详情失败(可能Cookie过期)，请检查Cookie状态"`，返回失败结果，**不猜测默认 SKU 盲发**。
- **多件卡密中途库存不足**（`buyNum > 1`，第 1..k 件成功扣卡，第 k+1 件返回 `null`）：停止调用发货 API，将已扣出的前 k 件内容写入 `content`（避免卡密蒸发），置 `state = -1`，`fail_reason = "卡密库存不足，已扣出部分卡密需人工核对补发"`，并通知告警。
- **虚拟发货 API 失败**（`consignDummyDelivery` 返回 `null`）：保留已生成的 `content`，置 `state = -1`，`fail_reason = "虚拟发货API失败"`。

---

## 7. 影响范围

| 文件路径 | 改动性质 | 所属 Step |
| :--- | :--- | :--- |
| `src/main/java/com/feijimiao/xianyuassistant/service/OrderService.java` | 新增 `ConsignDeliveryResult` 与 `consignDummyDeliveryWithConfigDetailed` | Step 1.1 |
| `src/main/java/com/feijimiao/xianyuassistant/service/impl/OrderServiceImpl.java` | 补齐锁、防重、SKU 解析、`buyNum` 循环、失败落库、截断告警标记 | Step 1.1 |
| `src/main/java/com/feijimiao/xianyuassistant/service/ApiDeliveryScheduler.java` | 去 `"凭证发货"` 覆盖、跳过 `state=-1`、失败/截断发邮件、修 `staggerAccounts` 位置 | Step 2.1 |
| `src/main/java/com/feijimiao/xianyuassistant/service/PendingOrderPollService.java` | 加 `xianyuAutoDeliveryOn == 1` 过滤、先同步 DB、禁发空内容、去 `"凭证发货"` 覆盖 | Step 2.2 |
| `src/main/java/com/feijimiao/xianyuassistant/controller/OrderController.java` | `consignDummyDelivery` 改调 `consignDummyDeliveryWithConfigDetailed` 并透传错误原因 | Step 2.3 |
| `src/test/java/com/feijimiao/xianyuassistant/service/impl/OrderServiceImplConsignConfigTest.java` | 新增单元测试 | Step 2.3 |
| `src/test/java/com/feijimiao/xianyuassistant/service/ApiDeliverySchedulerTest.java` | 新增单元测试 | Step 2.3 |
| `src/test/java/com/feijimiao/xianyuassistant/service/PendingOrderPollServiceTest.java` | 新增单元测试 | Step 2.3 |

> **前端影响**：无前端代码改动，无需重新构建 `vue-code/`；后端改动需重新编译并重启 Spring Boot 服务生效。

---

## 8. 分阶段实施计划

### Stage 1：核心虚拟发货能力收口（SKU + `buyNum` + 并发锁 + 失败落库）

#### Step 1.1：加固 `OrderService` 与 `OrderServiceImpl.consignDummyDeliveryWithConfigDetailed`

1. **唯一目标**
   - 在 `OrderService` 新增 `ConsignDeliveryResult` 与 `consignDummyDeliveryWithConfigDetailed`，在 `OrderServiceImpl` 实现完整的锁保护、防重检查、订单详情/SKU/`buyNum` 解析、失败落库与 200 字截断标记，旧方法 `consignDummyDeliveryWithConfig` 委托调用以保持兼容。
2. **前置条件 / 依赖**
   - 无前置依赖，可直接开工。
3. **完整文件路径与允许修改范围**
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/src/main/java/com/feijimiao/xianyuassistant/service/OrderService.java`
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/src/main/java/com/feijimiao/xianyuassistant/service/impl/OrderServiceImpl.java`
4. **类 / 方法 / 接口及方法签名**
   - `OrderService`：
     - 新增静态类 `ConsignDeliveryResult`（含静态工厂 `ok(String message, String content, boolean truncated)`、`skipped(String reason)`、`fail(String failReason, String content)`）。
     - 新增接口方法：`ConsignDeliveryResult consignDummyDeliveryWithConfigDetailed(Long accountId, String xyGoodsId, String orderId);`
     - 保留接口方法：`String consignDummyDeliveryWithConfig(Long accountId, String xyGoodsId, String orderId);`
   - `OrderServiceImpl`：
     - 新增注入：`@Autowired private OrderDetailFetcher orderDetailFetcher;`
     - 新增注入：`@Lazy @Autowired private OrderReconciliationService reconciliationService;`（**必须加 `@Lazy` 防止与 `OrderReconciliationServiceImpl` 循环依赖**）
     - 实现 `consignDummyDeliveryWithConfigDetailed(Long accountId, String xyGoodsId, String orderId)`
     - 保留 `consignDummyDeliveryWithConfig(Long accountId, String xyGoodsId, String orderId)`：内部调用 `consignDummyDeliveryWithConfigDetailed`，`result.isSuccess() ? result.getMessage() : null`。
5. **SQL**
   - 无 DB 变更；复用 `orderMapper.selectByAccountIdAndOrderId`、`orderMapper.updateOrderDetail`、`orderMapper.updateStateContentAndFailReason`、`orderMapper.updateConfirmState`、`orderMapper.insert`。
6. **具体改动逻辑（改前 / 改后）**
   - **改前**：
     - `consignDummyDelivery` 截断超 200 字仅 `log.info`；
     - `consignDummyDeliveryWithConfig` 无锁、无 `state == 1` / `hasUncertainWsSend` / 拼一刀检查；直接按 `skuId = null` 查配置；只取 1 次发货内容；无配置直接 `throw new BusinessException`；失败不更新 `state = -1` 与 `fail_reason`。
   - **改后**：
     - `consignDummyDelivery`：保留 200 字 / 3 张图截断，截断时改用 `log.warn("【账号{}】虚拟发货内容超过闲鱼200字限制，已截断: orderId={}, originalLen={}", accountId, orderId, tradeText.length())`（禁止打印卡密明文）。
     - `consignDummyDeliveryWithConfigDetailed`：
       1. 参数校验：`accountId == null || xyGoodsId == null || xyGoodsId.isBlank() || orderId == null || orderId.isBlank()` 直接返回 `ConsignDeliveryResult.fail("账号ID、商品ID或订单ID不能为空", null)`。
       2. 加订单级可重入锁：`try (OrderDeliveryLockRegistry.LockLease ignored = OrderDeliveryLockRegistry.acquire(accountId, orderId))`。
       3. 幂等与状态护栏：
          - 查 `XianyuGoodsOrder existingOrder = orderMapper.selectByAccountIdAndOrderId(accountId, orderId);`
          - 若 `existingOrder != null && Integer.valueOf(1).equals(existingOrder.getState())` → 返回 `ConsignDeliveryResult.skipped("订单已完成发货")`。
          - 若 `reconciliationService != null && reconciliationService.hasUncertainWsSend(accountId, orderId)` → 返回 `ConsignDeliveryResult.skipped("WS 发货 ACK 结果不确定，需人工核对")`。
          - 若 `existingOrder != null && Integer.valueOf(1).equals(existingOrder.getIsBargain()) && !"free_shipping_succeeded".equals(existingOrder.getBargainStage()) && !"ready".equals(existingOrder.getBargainStage())` → 返回 `ConsignDeliveryResult.skipped("拼一刀订单尚未完成免拼或刀成")`。
       4. 拉取订单详情解析 `skuId` 与 `buyNum`：
          - 调用 `OrderDetailFetcher.OrderDetailInfo detail = orderDetailFetcher.fetch(accountId, xyGoodsId, orderId);`
          - 若 `detail == null`：记录失败状态 `markConsignFailed(existingOrder, accountId, xyGoodsId, orderId, null, "获取订单详情失败(可能Cookie过期)，请检查Cookie状态")` 并返回 `ConsignDeliveryResult.fail(...)`。
          - 若 `existingOrder != null`，调用 `orderMapper.updateOrderDetail(existingOrder.getId(), detail.buyerUserName, detail.orderCreateTime, detail.paySuccessTime, detail.consignTime, detail.skuName, detail.goodsTitle, detail.totalPrice, detail.buyNum)` 补全订单信息。
          - 提取 `String orderSkuId = detail.skuId;` 与 `int buyNum = (detail.buyNum != null && detail.buyNum > 0) ? detail.buyNum : 1;`。
       5. 匹配发货配置：
          - 若 `orderSkuId != null && !orderSkuId.isBlank()`，先查 `autoDeliveryConfigMapper.findByAccountIdAndGoodsIdAndSkuId(accountId, xyGoodsId, orderSkuId)`；
          - 未命中再回退 `autoDeliveryConfigMapper.findByAccountIdAndGoodsIdNoSku(accountId, xyGoodsId)`；
          - 仍为 `null`：调用 `markConsignFailed(..., null, "商品无发货配置，请先配置自动发货")` 并返回 `ConsignDeliveryResult.fail(...)`（不再抛 `BusinessException`）。
       6. 按 `buyNum` 循环解析发货内容：
          - 构建 `DeliveryContext`（`sId` 优先 `existingOrder.getSid()`，为空回退 `orderId`；`buyerUserName` 优先 `detail.buyerUserName`，为空回退 `existingOrder.getBuyerUserName()`）。
          - 循环 `for (int i = 0; i < buyNum; i++)` 调用 `deliveryStrategyResolver.resolve(deliveryMode, ctx)`：
            - 若返回 `null`：若 `i == 0`，`failMsg` 按模式区分（文本未配置 / 卡密库存不足 / 未知模式）；若 `i > 0`，`failMsg = "卡密库存不足，已扣出部分内容需人工核对补发"`，且把已拼接的 `combinedContent.toString()` 传入 `markConsignFailed` 保留，返回 `ConsignDeliveryResult.fail(failMsg, partialContent)`。
            - 非空则用 `\n` 拼接到 `combinedContent`。
       7. 调用 `consignDummyDelivery(accountId, orderId, content, imageUrls)`：
          - 计算 `boolean truncated = content.length() > 200;`。
          - 成功（`result != null`）：
            - 若 `existingOrder != null`：`orderMapper.updateStateContentAndFailReason(existingOrder.getId(), 1, content, null)` + `orderMapper.updateConfirmState(accountId, orderId)`。
            - 若 `existingOrder == null`：新建 `XianyuGoodsOrder`（填齐 `buyerUserName`、`goodsTitle`、`skuName`、`totalPrice`、`buyNum`、`orderCreateTime`、`paySuccessTime`、`consignTime`、`pnmId = "api_" + orderId`、`content = content`、`state = 1`、`confirmState = 1`）并 `orderMapper.insert(record)`。
            - 返回 `ConsignDeliveryResult.ok(result, content, truncated)`。
          - 失败（`result == null`）：
            - 调用 `markConsignFailed(existingOrder, accountId, xyGoodsId, orderId, content, "虚拟发货API失败")`（保留已生成的 `content`，防卡密丢失），返回 `ConsignDeliveryResult.fail("虚拟发货API失败", content)`。
       8. 辅助方法 `markConsignFailed`：若 `existingOrder != null` 调用 `orderMapper.updateStateContentAndFailReason(existingOrder.getId(), -1, content, failReason)`；若 `existingOrder == null` 插入一条 `state = -1, confirmState = 0, pnmId = "api_" + orderId, content = content, failReason = failReason` 的失败记录。
7. **异常边界与安全 / 幂等 / 并发要求**
   - 严禁在日志中打印 Cookie、Token 或卡密明文。
   - `OrderDeliveryLockRegistry.acquire` 为 `ReentrantLock`，支持外层 `ApiDeliveryScheduler` / `PendingOrderPollService` 持锁重入，无死锁风险。
   - `OrderReconciliationService` 必须 `@Lazy` 注入，避免 Spring 启动循环依赖。
8. **禁止修改范围 / 禁止事项**
   - 禁止修改 `confirmShipmentToXianyu`、`freeShippingBargainOrder`、`queryPendingOrders`、`AutoDeliveryServiceImpl`。
   - 禁止移除 200 字 / 3 张图截断限制。
9. **验证命令 / 方式**
   - `./mvnw -q test-compile`
   - `./mvnw -q test -Dtest=OrderServiceImplConfirmTest`
10. **验收标准 / 完成判定与停止条件**
    - 编译与现有 `OrderServiceImplConfirmTest` 100% 通过；无 Spring 循环依赖风险。

---

### Stage 2：定时兜底、手动兜底与单笔入口对齐及测试验证

#### Step 2.1：修复 `ApiDeliveryScheduler` 定时兜底逻辑

1. **唯一目标**
   - 消除 `ApiDeliveryScheduler` 覆盖 `"凭证发货"`、失败死循环重试、漏发告警邮件、截断无提醒及对 WS 在线账号无效 `staggerAccounts()` 的问题。
2. **前置条件 / 依赖**
   - 依赖 Step 1.1 完成。
3. **完整文件路径与允许修改范围**
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/src/main/java/com/feijimiao/xianyuassistant/service/ApiDeliveryScheduler.java`
4. **类 / 方法 / 接口及方法签名**
   - 新增注入：`@Autowired(required = false) private EmailNotifyService emailNotifyService;`
   - 修改方法：`scheduledApiDelivery()`、`pollAndDeliver(Long accountId)`（签名不变）
   - 将 `staggerAccounts()`、`staggerOrders()`、首轮延迟抽为包级可覆写方法（或常量/字段可注入），便于 Step 2.3 单元测试不真实 sleep。
5. **SQL**
   - 无 DB 变更。
6. **具体改动逻辑（改前 / 改后）**
   - **改前**：
     - `scheduledApiDelivery()` 循环中，无论 `!webSocketService.isConnected(accountId)` 是否成立，末尾都调 `staggerAccounts()`；
     - `pollAndDeliver` 筛选条件只跳过 `state == 1`，不跳过 `state == -1`；
     - 调用 `orderService.consignDummyDeliveryWithConfig`，成功后又调用 `orderMapper.updateStateAndContent(latest.getId(), 1, "凭证发货")` 覆盖真实内容；
     - 失败仅 `log.error`，不更新 `state = -1`，不发告警邮件。
   - **改后**：
     - `scheduledApiDelivery()`：仅在 `!webSocketService.isConnected(accountId)` 且确实进入 `pollAndDeliver(accountId)` 后才执行 `staggerAccounts()`。
     - `pollAndDeliver(Long accountId)`：
       - 初筛与锁内二次检查均跳过：`existing != null && (Integer.valueOf(1).equals(existing.getState()) || Integer.valueOf(-1).equals(existing.getState()))`，以及 `hasUncertainWsSend`、`isBargainNotReadyForDelivery`。
       - 调用 `OrderService.ConsignDeliveryResult result = orderService.consignDummyDeliveryWithConfigDetailed(accountId, itemId, orderId);`
       - **删除** `orderMapper.updateStateAndContent(latest.getId(), 1, "凭证发货")`（落库已由 `OrderServiceImpl` 原子完成，保留真实发货内容）。
       - 结果分支处理：
         - `result.isSuccess()`：
           - 若 `result.isTruncated()`：记录 `log.warn`，若 `emailNotifyService != null` 发送告警邮件（`sendAutoDeliveryFailEmail(null, itemId, orderId, "API兜底发货成功但内容超过闲鱼200字限制已截断，请登录后台核对完整内容并联系买家补发")`）。
         - `result.isSkipped()`：仅记录 `log.info`，不发告警。
         - 否则（失败）：记录 `log.error("【账号{}】API发货失败: orderId={}, reason={}", accountId, orderId, result.getFailReason())`，若 `emailNotifyService != null` 调用 `emailNotifyService.sendAutoDeliveryFailEmail(null, itemId, orderId, result.getFailReason())`。
7. **异常边界与安全 / 幂等 / 并发要求**
   - 邮件发送异常必须 `try-catch` 吞掉并打 `log.warn`，禁止中断后续待发货订单处理。
   - 保持 `AtomicBoolean running` 防重入与 `AccountMtopPacer` 限流不变。
8. **禁止修改范围 / 禁止事项**
   - 禁止修改 `OrderServiceImpl`、`PendingOrderPollService`、`AutoDeliveryServiceImpl`。
   - 禁止移除 `OrderDeliveryLockRegistry.acquire` 或 `isBargainNotReadyForDelivery`。
9. **验证命令 / 方式**
   - `./mvnw -q test-compile`
10. **验收标准 / 完成判定与停止条件**
    - 编译通过，源码中不再出现 `"凭证发货"` 覆盖写入，且 `state == -1` 订单会被定时兜底跳过。

---

#### Step 2.2：修复 `PendingOrderPollService` 手动批量兜底逻辑

1. **唯一目标**
   - 给 `PendingOrderPollService.deliverPendingOrders` 补齐 `xianyuAutoDeliveryOn == 1` 商品开关过滤、前置 `syncOrdersToDb`、`itemId` 非空拦截，并移除 `"凭证发货"` 覆盖写入。
2. **前置条件 / 依赖**
   - 依赖 Step 1.1 完成。
3. **完整文件路径与允许修改范围**
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/src/main/java/com/feijimiao/xianyuassistant/service/PendingOrderPollService.java`
4. **类 / 方法 / 接口及方法签名**
   - 新增注入：`@Autowired private XianyuGoodsConfigMapper goodsConfigMapper;`
   - 修改方法：`public int deliverPendingOrders(Long accountId)`（签名不变）
5. **SQL**
   - 无 DB 变更；复用 `goodsConfigMapper.selectByAccountId(accountId)`。
6. **具体改动逻辑（改前 / 改后）**
   - **改前**：
     - 未调用 `syncOrdersToDb(accountId, pendingOrders)`；
     - 未过滤 `xianyuAutoDeliveryOn == 1`；
     - `itemId` 为空时直接调用 `orderService.consignDummyDelivery(accountId, orderId, null, null)` 发空内容；
     - 成功后调用 `orderMapper.updateStateAndContent(existing.getId(), 1, "凭证发货")` 覆盖真实内容；
     - 失败时覆写 `content = null` 可能擦掉已扣卡密。
   - **改后**：
     - 查出 `pendingOrders` 后先调用 `syncOrdersToDb(accountId, pendingOrders)`，保证订单基础字段（买家昵称、标题、价格等）已落库。
     - 查询 `goodsConfigMapper.selectByAccountId(accountId)`，收集所有 `Integer.valueOf(1).equals(config.getXianyuAutoDeliveryOn())` 的 `xyGoodsId` 到 `Set<String> autoDeliveryGoodsIds`；若集合为空直接 `return 0`。
     - 遍历 `pendingOrders`：
       - 若 `orderId == null || !"待发货".equals(orderStatus)` → `continue`。
       - 若 `itemId == null || itemId.isBlank() || !autoDeliveryGoodsIds.contains(itemId)` → 记录 `log.debug` 并 `continue`（**严禁调用 `consignDummyDelivery(..., null, null)` 发空文本**）。
       - 加锁 `OrderDeliveryLockRegistry.acquire(accountId, orderId)`，保留既有 `state == 1` / `hasUncertainWsSend` / `isBargainNotReadyForDelivery` 检查。
       - 调用 `OrderService.ConsignDeliveryResult result = orderService.consignDummyDeliveryWithConfigDetailed(accountId, itemId, orderId);`
       - 若 `result.isSuccess()`，`deliveryCount++`（**不再调用 `orderMapper.updateStateAndContent(..., 1, "凭证发货")` 或重复 `orderMapper.insert`**）。
       - 若失败，仅记录 `log.error`（状态与 `fail_reason` 已由 `OrderServiceImpl` 准确落库，不再把已扣卡密的 `content` 覆写为 `null`）。
7. **异常边界与安全 / 幂等 / 并发要求**
   - 手动兜底允许对先前 `state = -1` 的订单进行人工重试（与定时兜底区分），但依然严格拦截 `state == 1`、`hasUncertainWsSend` 与未就绪拼一刀订单。
8. **禁止修改范围 / 禁止事项**
   - 禁止修改 `syncOrdersToDb`、`buildOrderRecord`、`enrichFromDetailApi` 的核心同步逻辑（保持向下兼容）。
9. **验证命令 / 方式**
   - `./mvnw -q test-compile`
10. **验收标准 / 完成判定与停止条件**
    - 编译通过，源码中不再出现 `"凭证发货"` 覆盖写入与 `consignDummyDelivery(accountId, orderId, null, null)` 空发货调用。

---

#### Step 2.3：对齐 `OrderController.consignDummyDelivery` 并补齐核心单元测试

1. **唯一目标**
   - 让单笔手动凭证发货接口 `OrderController.consignDummyDelivery` 使用 `consignDummyDeliveryWithConfigDetailed` 并准确返回错误原因；补齐 3 个核心单元测试类并全部跑通。
2. **前置条件 / 依赖**
   - 依赖 Step 1.1、Step 2.1、Step 2.2 完成。
3. **完整文件路径与允许修改范围**
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/src/main/java/com/feijimiao/xianyuassistant/controller/OrderController.java`
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/src/test/java/com/feijimiao/xianyuassistant/service/impl/OrderServiceImplConsignConfigTest.java`（新增）
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/src/test/java/com/feijimiao/xianyuassistant/service/ApiDeliverySchedulerTest.java`（新增）
   - `/Users/iamlzy/My/MyCode/XianYuAssistant/src/test/java/com/feijimiao/xianyuassistant/service/PendingOrderPollServiceTest.java`（新增）
4. **类 / 方法 / 接口及方法签名**
   - `OrderController.consignDummyDelivery(@RequestBody ConsignDummyReqDTO reqDTO)`（接口路径与字段不变）
5. **SQL**
   - 无 DB 变更。
6. **具体改动逻辑（改前 / 改后）**
   - `OrderController.consignDummyDelivery`：
     - 改前：调用 `orderService.consignDummyDeliveryWithConfig(...)`，返回 `null` 时固定返回 `"凭证发货失败"`。
     - 改后：调用 `OrderService.ConsignDeliveryResult result = orderService.consignDummyDeliveryWithConfigDetailed(...)`；
       - `result.isSuccess()` → `ResultObject.success(result.getMessage())`；
       - `result.isSkipped()` → `ResultObject.failed(result.getFailReason())`；
       - 失败 → `ResultObject.failed(result.getFailReason() != null ? result.getFailReason() : "凭证发货失败")`。
   - **单元测试覆盖点（必须全部编写并断言）**：
     1. `OrderServiceImplConsignConfigTest`：
        - 多规格订单：先调 `OrderDetailFetcher.fetch` 拿到 `skuId` 与 `buyNum=2`，优先命中 SKU 配置，调用 `deliveryStrategyResolver.resolve` **2 次**并 `\n` 拼接后调 `consignDummyDelivery`，落库 `state=1` + 真实拼接内容 + `confirm_state=1`；
        - SKU 配置不存在时回退无 SKU 基础配置；
        - 内容超过 200 字时 `result.isTruncated() == true`，且库里保存完整内容；
        - 订单详情拉取失败（`fetch == null`）时落库 `state=-1` 与 `fail_reason`，不调 `consignDummyDelivery`；
        - `buyNum=2` 第 2 次取卡返回 `null` 时，保留第 1 张已扣卡密到 `content`，落库 `state=-1`，不调 `consignDummyDelivery`；
        - 已发货订单（`state=1`）或 `hasUncertainWsSend=true` 直接 `skipped=true`，不扣卡密不调 API。
     2. `ApiDeliverySchedulerTest`：
        - 定时兜底成功后不再覆盖 `content` 为 `"凭证发货"`；
        - 跳过 `state == -1` 与 `state == 1` 的订单（不会死循环重试）；
        - 失败时调用 `emailNotifyService.sendAutoDeliveryFailEmail`；
        - 成功但 `truncated == true` 时发送截断提醒邮件；
        - WS 已连接的账号不触发 `pollAndDeliver`，也不调用 `staggerAccounts`。
     3. `PendingOrderPollServiceTest`：
        - 仅对 `xianyuAutoDeliveryOn == 1` 的商品执行兜底发货，未开启的商品跳过；
        - `itemId` 为空的订单跳过，绝不调用 `consignDummyDelivery(..., null, null)`；
        - 成功后不覆盖 `"凭证发货"`；
        - 拼一刀未就绪订单（`isBargain=1, bargainStage="pending"`）跳过。
7. **异常边界与安全 / 幂等 / 并发要求**
   - 测试不得依赖真实网络、真实 Cookie 或真实 SQLite 文件（全 Mockito 隔离）。
8. **禁止修改范围 / 禁止事项**
   - 禁止修改 `OrderController` 中其他与本次无关的接口（`listOrders`、`confirmShipment`、`getOrderDetail`、`getPendingOrders`）。
9. **验证命令 / 方式**
   - `./mvnw -q test -Dtest=OrderServiceImplConsignConfigTest,ApiDeliverySchedulerTest,PendingOrderPollServiceTest,OrderServiceImplConfirmTest,AutoDeliveryImageConfirmFlowTest,BargainFreeShippingTest,OrderReconciliationServiceTest`
   - `git diff --stat`
10. **验收标准 / 完成判定与停止条件**
    - 上述 7 个测试类全部 100% PASS，且 `git diff --stat` 仅包含第 7 节列出的文件。

---

## 9. 验收标准

1. **多规格 + 多件发货**：兜底 API 发货能按订单真实 `skuId` 匹配对应 SKU 规则，并按 `buyNum` 扣发对应份数卡密/内容。
2. **数据真实性**：发货成功后 `xianyu_goods_order.content` 保留真实发货内容，不再出现被覆盖为 `"凭证发货"` 的情况。
3. **失败闭环与防死循环**：定时兜底失败后订单落库 `state = -1` 及真实 `fail_reason` 并发送失败邮件，后续轮询不再重复重试同一失败单。
4. **开关与空参防护**：手动批量兜底仅处理 `xianyuAutoDeliveryOn == 1` 且 `itemId` 非空的订单，绝不向买家发空内容。
5. **平台限制与告警**：保留闲鱼 200 字 / 3 张图截断，截断时打 `WARN` 日志并在定时兜底发提醒邮件。
6. **零回归**：既有发货、确认发货、拼一刀、对账补偿单元测试全部通过。

---

## 10. 安全设计与高频缺陷自检、风险与回滚

### 10.1 安全与高频缺陷自检
1. **防越权（IDOR）**：所有查询与更新（订单、商品配置、自动发货配置）均严格携带 `accountId`，不跨账号读取或写入。
2. **并发与唯一约束**：全部 3 条 API 发货入口统一通过 `OrderDeliveryLockRegistry.acquire(accountId, orderId)` 串行化，锁内二次校验 `state == 1`、`hasUncertainWsSend` 与拼一刀阶段，杜绝 WS 与兜底并发双发卡密。
3. **防卡密蒸发**：多件取卡中途库存不足或虚拟发货 API 失败时，将已扣出的 `content` 保留在失败记录中，不覆写为 `null`。
4. **敏感信息脱敏**：日志严禁输出 Cookie、Token 或完整卡密明文，仅记录 `orderId`、长度与脱敏错误摘要。
5. **Spring 循环依赖防护**：`OrderServiceImpl` 注入 `OrderReconciliationService` 强制使用 `@Lazy`，规避与 `OrderReconciliationServiceImpl` 的循环依赖。

### 10.2 风险与回滚
- **风险**：若某个单规格历史商品从未同步过订单详情（或 Cookie 临时异常导致 `OrderDetailFetcher.fetch` 返回 `null`），兜底发货会安全中止并置 `state = -1`（相比旧逻辑盲发默认配置更安全，但需要用户及时更新 Cookie 后手动重发）。
- **回滚方案**：本方案无任何数据库 Schema 变更或数据迁移，纯 Java 业务逻辑修改；如需回滚，直接 `git revert` 对应提交并重启后端服务即可完整恢复。
