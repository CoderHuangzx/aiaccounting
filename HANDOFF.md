# HANDOFF — AI 记账（Android）

> 交接时间：2027-01-02
> 代码库：`D:\aiCodeProject\aiaccounting`，分支 `main`
> 应用代码最新提交：`6e6460a`，tag `v0.2.4`（整理本文件会产生一个仅文档提交）
> 接手第一件事：读根目录 `AGENTS.md`（每次改动都要 commit；改动要配/更新测试，交付前所有测试通过）。

## 0. 一分钟接手

- 这是一个**个人自用、数据全部在本机的 Android 记账 App**（包名 `com.aiaccounting`），蓝白 UI，Kotlin + Compose + Room。没有后端、没有登录账号。
- 自动记账的原则是 **“宁可漏记，也不错记”**：通知捕捉、读屏、截图 OCR 认出来的记录都先写入「待确认收件箱」（`status=PENDING`），**只有用户点 ✓ 才进入正式账本**（`CONFIRMED`）。不要改成自动确认。
- 最后一次完整验证（2026-12-28）：**202 个 JVM 测试**、**87 个模拟器仪器测试**全部通过。仓库里保留了对应的测试结果 XML。
- 真机最后一次核对（2026-12-28 20:00 左右）：安装了 `v0.2.4`（versionCode 7），数据库 `user_version=6`，**69 条正式流水 + 1 条待确认（id=83，乐刻运动 ¥143.00）**，50 个分类，292 条 raw captures；无障碍服务已绑定，通知监听已连接。
- 最需要小心的地方（详述见后文）：
  1. **不要在真机连着 ADB 时跑 `connectedDebugAndroidTest`**——它会卸载 App、清空真实账本数据（已踩坑两次；Gradle 已有护栏，但别绕过）。
  2. Android 17 真机上 Espresso 的 Compose UI 测试会因系统移除 `InputManager.getInstance()` 而失败，交互测试只能在 Android 14 模拟器 `aiacc` 上跑。
  3. 微信 8.0.81+ **服务端清空无障碍节点**，所以微信走「无障碍截屏 + 端侧 OCR」；不要试图改规则或绕过/降级微信。
  4. 手机 App 被**强行停止**后，无障碍会进 `Crashed services`、通知监听会掉线，但系统设置里仍显示“已开启”；此时「设置/运行状态」可能误报正常。安装新 APK 后也要重新检查。
  5. 最近一次非代码任务：手机**勿扰模式**被打开导致所有来电/微信通知无声；2026-12-29 已通过小米互联的「妙享桌面」把它关闭。与 App 代码无关。

---

## 1. 项目背景与当前能力

- 目标：个人 Android 记账 App，界面参考美付钱包 / 小米钱包截图（蓝白、卡片化、自建键盘/滚轮/图标）。
- 技术栈：
  - Kotlin `2.0.21`，Jetpack Compose（Material3，自建主题）
  - AGP `8.5.2`，Gradle `8.9`，JDK 17（本机 `D:\tools\jdk-17.0.21.1+2`）
  - compileSdk 34 / minSdk 26 / targetSdk 34
  - Room `2.6.1`（KSP），本地 SQLite `aiaccounting.db`
  - Paparazzi `1.3.5` 界面快照；JUnit4；MockWebServer
  - ML Kit `com.google.mlkit:text-recognition-chinese:16.0.1`（bundled 中文模型，离线）
- 主要输入：
  - **手动记账**：支出/收入、二级分类、金额表达式（`12+8`）、备注、日期时间滚轮、编辑/删除/搜索/报表（周月年）
  - **通知捕捉**：`NotificationListenerService`，覆盖微信、支付宝、淘宝、京东、美团、抖音、拼多多（`PaymentParser`）
  - **读屏记账**：`AccessibilityService`，淘宝/天猫/京东/抖音/拼多多/美团订单页（`OrderScreenParser`）；支付宝账单详情（`AlipayBillScreenParser`）
  - **微信 8.0.81+ 截屏 OCR**：`AccessibilityScreenshot` + `ScreenTextRecognizer` → `WeChatPayScreenParser`
  - **账单导入**：支付宝 CSV / 微信 xlsx（`AlipayBillParser` 是 CSV 导入，和 `AlipayBillScreenParser` 读屏解析不是一回事）
  - 云备份：手写 WebDAV（坚果云），CSV 账本 + 商户规则 + 捕捉日志
- 其他：
  - 两级分类管理（增删改、子分类、商户规则）
  - 崩溃本地留档 `CrashStore`
  - 运行状态自检 `HealthChecks` / `HealthScreen`
  - 待确认 inbox 有记录时发系统通知 `PendingNotifier`，点通知直达收件箱
  - 锁定/隐藏 overlay 锚点保持后台（`OverlayAnchorService`）
- 设计/文档：`README.md`、`docs/design.md`、`docs/mvp-scope.md`。

### 数据模型不变量

- 金额一律 `Long` 分；时间一律 epoch millis；日期运算用 `java.time`，展示/自然日按 `Asia/Shanghai`（跟随系统时区）。
- `TxSource` 只有 `MANUAL` / `NOTIFICATION` / `IMPORT`。**读屏、截图 OCR 也写 `NOTIFICATION`**（所以跨来源判重的 SQL 过滤 `source='NOTIFICATION'`）。
- 去重：
  - `DedupKey.fromChannel(tradeNo)` → `ch:` + 单号后 8 位
  - 没单号时 `DedupKey.fallback(amountCents, occurredAt, merchant)` → `auto:<金额分>:<10分钟桶>:<商户前缀>`
  - `AccountingRepository.addCapturedTransaction` 还有第二道：同金额、`occurredAt ± 2h` 内已有 `NOTIFICATION` 来源记录 → 返回已有 id，不重复插入
- 自动捕捉只写 `PENDING`。`raw_captures` 留原文/是否解析成功/失败原因，用于调规则。
- `findSimilar`（账单导入预览）是“金额 + 时间窗”不限来源的判重，和 `findAutoDuplicate` 不同。

---

## 2. 本轮对话中所有用户需求（按时间）

| # | 用户要求 | 状态与落点 |
| --- | --- | --- |
| R1 | 参考小米钱包「AI 记账」的分类管理，做**两级分类**（一级 + 可添加的子分类，记账时可选择子分类） | ✅ `d393a6d`，v0.2.1；`categories.parentId` 迁移 v4→v5；`EntrySheet` 可同时选一级+二级；报表按一级汇总 |
| R2 | 待确认收件箱有数据时**发送/弹出通知** | ✅ `c05d63a`，v0.2.1；`PendingNotifier`（channel `pending_inbox`，id 1001），点通知通过 extra `open_inbox` 直达收件箱；确认完自动撤掉 |
| R3 | 手机连上了：验证、推送、发 GitHub、**更新 md 文档** | ✅ v0.2.1/后续每版都按此流程（README/design/screenshots 更新） |
| R4 | **京东支付没记录**：11-23 22:35:23 ¥17.46、12-03 23:27:31 ¥139.15（京东白条） | ✅ v0.2.2 `3e13842`；主因是京东订单页 Taro/webview 无无障碍文本（实测 dump 12KB、0 text），**京东自动读屏无解**；解析器补齐 + 未解析订单页留档；两笔已手动补录；只能账单导入/手动 |
| R5 | **微信支付数据读取全部有问题，全是手动录的** | ✅ v0.2.3 `7a61f2b`；根因微信 8.0.81 服务端清空无障碍节点（实测 1 个空节点/0 text）；改为无障碍截屏 + ML Kit 中文 OCR（详见下文） |
| R6a | 分类中**加入「娱乐」模块如图 1** | ✅ v0.2.4 `6e6460a`；娱乐下 7 个子分类：棋牌桌游 / 演出 / 足浴按摩 / 运动健身 / 电影 / 约会 / 电子游戏 |
| R6b | 修复图 2 的 bug：**支付宝未自动记账**（乐刻运动 ¥143.00，2026-12-28 10:28:32，花呗） | ✅ v0.2.4；两个根因：① App 被强停后无障碍/通知监听均掉线；② `WATCHED_PACKAGES` 漏了支付宝包名。另新增支付宝账单详情读屏兜底；¥143 已入待确认（未替用户确认） |
| R7 | 手机通过**小米互联服务**连电脑后，通知无声音（包括通话和微信） | ✅ 2026-12-29 排查：手机**勿扰模式**开着，已关闭；音量与别的设置正常。非仓库代码改动 |
| R8 | 把当前对话整理为 `HANDOFF.md` 供 Codex 接手 | 即本文件 |

**跨需求的工作约定**：每次修复都要有 commit，并推送；每个版本要 version bump、tag、GitHub Release 上传 APK（`AI-JiZhang-vX.Y.Z.apk`）；同步更新 README/design 文档与相关截图。最新发版 `v0.2.4`：<https://github.com/CoderHuangzx/aiaccounting/releases/tag/v0.2.4>。

---

## 3. 已完成工作（按版本）

### v0.1.x / v0.2.0（早先版本，简要）
- 手动记账闭环、日期时间选择、编辑/删除、搜索、报表、内置 HarmonyOS Sans SC 字体
- 通知捕捉 + 待确认收件箱 + 捕捉日志 + 商户分类自学习
- 读屏记账（淘宝/京东/抖音/美团/拼多多），金额必须带标签（实付/退款金额等）；防自我记账死循环
- 支付宝 CSV / 微信 XLSX 导入（GBK/UTF-8、Excel 序列号转时间）
- WebDAV 备份（坚果云子目录 `aiaccounting/`，账本/规则/捕捉日志）
- 运行状态自检、按来源开关等
- 详细变更看 `git log --oneline`。

### v0.2.1（`52962d5`，含 `d393a6d` 两级分类与 `c05d63a` 通知）
- 两级分类；待确认 inbox 系统通知与点击跳转；`HealthScreen`；截图像素快照更新。
- WeChat 个人收款码读屏（随后被 8.0.81 清空节点打败）；
- 关键文件：`PendingNotifier.kt`、`MainActivity.kt`（`EXTRA_OPEN_ENTRY` / `EXTRA_OPEN_INBOX`）、`AppRoot.kt`、`HealthChecks.kt`、`HealthScreen.kt`、`AndroidManifest.xml`（POST_NOTIFICATIONS）、`ic_stat_pending.xml`；`CategoryEntity.parentId`、`AppDatabase` v5。

### v0.2.2（`3e13842`）— 京东订单漏记
- **真因**：京东订单详情页是 Taro/webview，无障碍树只有空节点（`uiautomator dump` 约 12KB、0 个 text；`实付款`/`订单编号` 都读不到），读屏永远拿不到。
- 顺带修的真 bug：
  - `OrderScreenParser.ORDER_WORDS` 补 `已签收` / `已完成` / `交易成功` / `已确认收货`；`实付款 + 订单编号` 同时出现时也认订单详情页
  - 新增 `DISCOUNT`，先剔除“共减/已减/立减/优惠/省/返/券”金额；否则“实付款 共减¥9.04 合计¥17.46”会记成 9.04
  - 看像订单页却解析不到 → `raw_captures` 留一条 `订单页（未解析）`
- 新增 `JdOrderScreenParserTest`（5 例真实文案）
- 两笔京东消费用人工补录（¥17.46 餐饮/百草味京东自营旗舰店，¥139.15 购物/ATK京东自营旗舰店，账户银行卡，备注带京东白条订单号）。

### v0.2.3（`7a61f2b`）— 微信 8.0.81 截图 OCR 兜底

**根因证据**
- 微信 8.0.81（versionCode 3240，手机 2026-12-16 更新）服务端下发 `AccExptService.needClearNodeInfo` / `MMAccessibilityDelegateWrap`，把整棵无障碍树清空。
- 真机 `uiautomator dump`：整页只有 1 个空节点、0 个 text；截图正常（不是 FLAG_SECURE）；其他 App 正常。
- 参考：钱迹公告 <https://docs.qianjiapp.com/blogs/wechat_8081_auto_record.html>、Tally issue #20。**不要做改微信/注入/伪造签名等绕过，也不要建议降级微信。**

**方案**
- `accessibility_order_service.xml` 加 `android:canTakeScreenshot="true"`；`AccessibilityScreenshot.capture(service)` 用 `AccessibilityService.takeScreenshot(Display.DEFAULT_DISPLAY, ...)`（API 30+），`Bitmap.wrapHardwareBuffer(...).copy(ARGB_8888)`，finally 关闭/回收，失败/限流返回 null。
- `ocr/ScreenTextRecognizer.kt`：ML Kit bundled 中文识别（离线），返回 `textBlocks → lines → text` 行列表；每次 start 懒加载 client，service `onDestroy` 关闭。
- `OrderAccessibilityService` 中只对 **微信 `texts.isEmpty()`** 的情况走 OCR；旧版微信/其他 App 不走 OCR。
- 触发：`TYPE_WINDOW_STATE_CHANGED` → 发信号；切页后 **4.5 秒内**的 `TYPE_WINDOW_CONTENT_CHANGED` 也发信号（手机详情页刚打开是“加载中”）；之后聊天消息/输入不截。
- worker：`Channel.CONFLATED`（只保留最新请求）；固定延迟 `500ms` 等渲染；排水；`canRun` 要：自动来源开、屏幕交互且未锁、`activePackageNow()==com.tencent.mm`。`MIN_WECHAT_OCR_INTERVAL_MS=1200`、`WECHAT_OCR_COOLDOWN_MS=800`、截图超时 2s、OCR 超时 5s。**冷却后不要 drain 掉新请求**（曾经把「列表→详情」的详情请求吞掉）。
- 对 OCR 结果用 `WeChatPayScreenParser.parseOcr()`，比无障碍解析多一道 `looksLikePaymentPage` 闸：要有 `交易单号/转账单号`，或 `当前状态`+时间/方式字段，或状态词 + 至少两个页面特征词。
- `saveWeChatParsed` 共用：`WeChatCaptureGate.isRecent(occurredAt, now)` —— 详情页带支付时间时必须 **30 分钟内**（未来 >5 分钟拒绝）；成功页没有时间则用 now；用 `tradeNo` 或 type+amount+merchant 作 prefs `order_screen.last_signature`（12h）；写 `raw_captures`（标题 OCR 前缀 `截图 OCR：`，text 截 400）/ `addCapturedTransaction(... tradeNo=parsed.tradeNo)` / `PendingNotifier.show`；note 前缀 `截图 OCR：`。
- OCR 原文适配（真实 ML Kit 输出验证过）：
  - `normalize` Unicode 负号 `−–—－﹣` → `-`，全角冒号→半角，NBSP→空格；
  - 关键词/日期/交易单号在去空白文本上匹配（OCR 会字间加空格）；
  - 金额匹配要保留空白的 spaced 文本（避免上一行交易单号末位数字贴住负号时负向后顾误伤）；
  - 金额支持千分位 `1,202.33`；
  - 交易单号 `TRADE_NO` 优先，找不到用整页唯一长数字 `LONG_NUMBER`（两列布局 ML Kit block 顺序错位，标签和值不相邻）；
  - 支付时间 `PAY_TIME` 优先，找不到用 `ANY_DATE_TIME`（真机 OCR 把「支付时间」读成「支付时闻」）；
  - 商户：`付款/转账-给XXX` → 金额上一行 → 整页第一个像商户名的行（排除 VPN/5G 等状态栏词）；
  - 微信 OCR 结果没有单独的 categoryHint，仍走 `resolveCategoryId(merchant, type)`（商户规则 → 默认「其他」）。
- 测试：`WeChatPayScreenParserTest` 加 7 例（真实 OCR 行、unicode/千分位、成功页、聊天负例、收入详情、MLKit 错位行、商户行顺序），新增 `WeChatCaptureGateTest` 3 例、`ScreenTextRecognizerTest` 仪器冒烟（合成中文支付页，只断言中文词，不依赖金额/长单号 OCR 稳定性）。
- 真机验证：打开账单详情页，ML Kit 正确解析 `EXPENSE 350 分 只是不想失去您 2026-12-23 08:52:18 交易单号 ...`；因已超过 30 分钟被时间闸拒绝，没产生重复。调试时曾因日期未解析产生过一条错误待确认 + capture，已清理（`id=82` 删除、`raw_captures 307` 删除）。
- 注意：**微信“支付成功”页面的真实新支付还没有用真钱验证过**；已验证的是账单详情页 OCR。
- APK 从约 15MB 增大到约 61MB（ML Kit 4 个 ABI 的 native 模型）。未做 ABI split。

### v0.2.4（`6e6460a`）— 娱乐子分类 + 支付宝账单详情兜底

**需求 R6a：娱乐子分类**
- `SeedData.entertainmentSubCategories`：
  `棋牌桌游 🀄, 演出 🎭, 足浴按摩 💆, 运动健身 🏋️, 电影 🎬, 约会 💌, 电子游戏 🎮`（顺序固定）。
- `AppDatabase.version` 5 → 6，新增 `MIGRATION_5_6`：
  - 找 `kind='EXPENSE' AND parentId IS NULL AND name='娱乐'` 的父分类；
  - 旧内置「游戏」→ 改名「电子游戏」，**保留 id** 和已有流水引用；
  - 旧「旅行」只有在**没有任何流水引用**（`NOT EXISTS SELECT 1 FROM transactions t WHERE t.categoryId = categories.id`）时删除；有引用不删（极端老数据会留 8 个）。
  - 缺失的种子名 insert，已有更新 `sortOrder` + `emoji`。
  - 全新安装的 seed 直接是新列表。
- 真机验证：升级后 `user_version=6`，娱乐 children = 7 个按顺序；总分类 50；原有流水 69 条不变。
- 测试：`SubCategoryTest` 加一条“娱乐下是截图里的七个子分类且顺序一致”。

**需求 R6b：支付宝未自动记账**
- 真实时间线/证据：
  - 用户 2026-12-28 10:28:32 在支付宝自动续费花呗扣款 ¥143.00（乐刻运动，账单分类“运动户外”）。
  - 系统 exit-info：`2026-12-24 17:17:35 pid=25641 reason=10 (USER REQUESTED) subreason=21 (FORCE STOP) description=stop com.aiaccounting due to set debug app`。
  - 因此之后：`dumpsys accessibility` → ours 不在 Bound services，而在 `Crashed services`；`dumpsys notification` → `enabled_notification_listeners` 仍包含我们，但 **`Live notification listeners` 里没有**。12-24 11:01 后 DB 完全没有自动捕捉。
  - 12-28 支付宝的交易提醒通知其实一直挂在通知栏：「你有一笔143.00元的支出，点击领取45个支付宝积分。使用花呗支付，请及时还款。」`PaymentParser` 本来就能解析（已加 exact-text 单测）。
  - 另一代码 bug：`accessibility_order_service.xml` 的 `packageNames` 里有 `com.eg.android.AlipayGphone`，但 `OrderAccessibilityService.WATCHED_PACKAGES` **漏了它** → 所有支付宝事件在入口被 return 掉。v0.2.4 已加回来。
- 代码：
  - `AlipayBillScreenParser`：要求文本有 `账单详情`、`支付时间`、`付款方式`、状态 `交易成功` 或 `支付成功`，且有独占一行的负号金额（`^[-−–—]\s*[¥￥]?\s*[0-9][0-9,]*(?:\.[0-9]{1,2})?$`），同时不在 `交易关闭/交易失败/已关闭/退款成功/已退款` 拒绝词里。返回 `amountCents/type=EXPENSE/merchant/occurredAtMillis/categoryHint/evidence`。
  - 商户：`联系商家` 的后一行（真机 BFS 是 `联系商家`→`乐刻运动`，DFS 也是附近）且像名字 → 否则 `收款方全称/商户全称/收款方` 下一行（乐刻 → 杭州乐刻网络技术有限公司）。
  - 时间：从 `支付时间` 标签附近/整页的 `yyyy-MM-dd HH:mm:ss` 解析，用 `ZoneId.systemDefault()`。
  - `AlipayBillCaptureGate`：`MAX_AGE_MS=24h`、`MAX_FUTURE_MS=5min`；只认 24h 内。较宽是为“漏了通知，第二天/晚上点开账单详情仍能补记”。截止这次，用户 19:41 打开详情仍在 24h 内。
  - `OrderAccessibilityService.onAccessibilityEvent`：在 `texts.isEmpty()` 检查后，若前景包是支付宝先跑 `AlipayBillScreenParser.parse(texts)`；命中则 `saveAlipayBill` 并 return；否则继续走原来的 `OrderScreenParser`。
  - `saveAlipayBill`：signature=`alipay-bill|occurredAtMillis|amountCents|merchant`，复用 `order_screen` prefs（12h）；写 raw capture（title=bill.evidence，parsed=true）；`accountId=支付宝`；`resolveCategoryId(merchant, EXPENSE)`（没规则→默认「其他」）；`addCapturedTransaction(... occurredAt=bill.occurredAtMillis, source=NOTIFICATION)`；`PendingNotifier.show(... "支付宝账单")`；note=`读屏：支付宝账单 交易成功 ¥143.00（支付宝分类：运动户外）`。
  - 测试：`AlipayBillScreenParserTest` 8 例（真实 BFS 39 行、unicode 减号、交易关闭、退款成功、无支付时间、聊天负例、正数金额、商户 fallback），`AlipayBillCaptureGateTest` 2 例，`PaymentParserTest` 新加 143 通知原文 1 例，`AccessibilityPackageCoverageTest` 断言 XML 的 packageNames 集合 == `WATCHED_PACKAGES`。
  - `OrderAccessibilityService.companion` 改成 `internal companion object` 是为了测试能读 `WATCHED_PACKAGES`。
- 真机修复后验证：
  - 重新绑定无障碍（`settings put secure enabled_accessibility_services` 先去掉再恢复，包括已有的 `com.mipay.wallet/com.google.android.accessibility.selecttospeak.SelectToSpeakService`，别随手删掉它）、`accessibility_enabled=1`；`cmd notification allow_listener` 后 live。
  - 打开 Alipay 账单详情 → 新逻辑命中，DB 新增：
    - `transactions.id=83`：EXPENSE，14300，merchant `乐刻运动`，status `PENDING`，source `NOTIFICATION`，occurredAt `1798424912000`（2026-12-28 10:28:32 +08），dedupKey `auto:14300:2997374:乐刻运动`，note 如上
    - `raw_captures.id=309`，parsed=1，`支付宝账单 交易成功 ¥143.00`（注：调试首版 title 带 `支付宝账单：` 前缀造成重复文案，后来代码改短；此历史行未重写，无害）
  - 最终 DB 状态：tx **70**（69 confirmed + 1 pending），pending 1，captures 292，categories 50，user_version 6。
  - **没有替用户点确认**，需用户在待确认收件箱点 ✓（或 ✕ 忽略）。当前该条分类落入「其他」，确认后可以改成 娱乐→运动健身；未做按支付宝“运动户外”自动映射。
  - 无障碍 + 通知监听均确认 Bound / Live；重启 adb server 后仍然在。安装 APK 后**通知监听再次掉线**，已用 `cmd notification allow_listener` 重新激活；见下节。

### 2026-12-29 非代码任务：手机通知/通话无声
- 当时无线 ADB 没有广播，`adb devices` 无设备（后面用 PC 的「小米互联服务」→「妙享桌面」/`MiScreenShare.exe` 窗口 `跨屏协作`，CUA 操作手机屏幕；`hyperConnect.exe` 是 Electron 窗口，UIA 树不可用，靠截图坐标）。
- 排查：手机「设置 → 声音与触感」：`静音模式` OFF、`静音时屏蔽媒体音` OFF、铃声/通知/闹钟音量约 70%/85%/95%（媒体约 25%），**`勿扰模式 已启用`**；状态栏有月亮图标；DND 里 `定时开启 未启用`、`仅在锁屏时生效` OFF、`允许来电提醒=所有收藏联系人`、`重复来电提醒` ON。
- 操作：`设置 → 声音与触感 → 勿扰模式` 关掉顶部总开关 → 提示「勿扰已关闭」，状态栏月亮消失，控制中心的铃铛方块由红变灰，声音页显示 `勿扰模式 未启用`。
- 互联相关观察：`设备互联` 开启；妙享桌面/应用接力/跨设备通话/通信共享/跨设备剪贴板/跨设备相机 已开启；`跨设备通知` 未开启。没有改这些开关。**没有证据说明是互联服务导致静音**；直接根因是手动开启的勿扰模式。已在最终答复中说明，并保留后续「若通话只在电脑响可关跨设备通话」提示。

---

## 4. 当前代码结构 & 与本轮相关的重要文件

（只列和本次交接最相关；完整列表见仓库）

### 自动捕捉主链路
- `app/src/main/java/com/aiaccounting/accessibility/OrderAccessibilityService.kt`
  - 单一无障碍服务，负责：订单页读屏、旧版微信读屏、微信 8.0.81 OCR worker、支付宝账单详情读屏。
  - `WATCHED_PACKAGES`（现在含 `com.eg.android.AlipayGphone`、`com.tencent.mm` 等 9 个）；`onAccessibilityEvent` 先用 `rootInActiveWindow?.packageName ?: activeWindowPackage()` 双重校验，再按包名分支。
  - `collectTexts` 是 **BFS** 文本遍历（上限 400 节点/200 文本）；本轮新增的 Alipay / WeChat OCR 测试基于 BFS 顺序。
  - 常量和时限：`OCR_SETTLE_MS=500`、`MIN_WECHAT_OCR_INTERVAL_MS=1200`、`WECHAT_OCR_COOLDOWN_MS=800`、`WECHAT_PAGE_LOAD_WINDOW_MS=4500`、`SCREENSHOT_TIMEOUT_MS=2000`、`OCR_TIMEOUT_MS=5000`、`DEDUPE_WINDOW_MS=12h`。
  - `saveWeChatParsed` 与 `saveAlipayBill` 都写 capture + pending + PendingNotifier，都有 prefs `order_screen` 12h 防抖。
- `.../accessibility` 之外：
  - `app/src/main/java/com/aiaccounting/ocr/AccessibilityScreenshot.kt`（v0.2.3 新增）
  - `app/src/main/java/com/aiaccounting/ocr/ScreenTextRecognizer.kt`（v0.2.3 新增；ML Kit 懒加载，`close()`）
  - `app/src/main/java/com/aiaccounting/domain/WeChatPayScreenParser.kt`（v0.2.3 大改；`parse` + `parseOcr`）
  - `app/src/main/java/com/aiaccounting/domain/WeChatCaptureGate.kt`（v0.2.3 新增）
  - `app/src/main/java/com/aiaccounting/domain/AlipayBillScreenParser.kt`（v0.2.4 新增）
  - `app/src/main/java/com/aiaccounting/domain/AlipayBillCaptureGate.kt`（v0.2.4 新增）
  - `app/src/main/java/com/aiaccounting/domain/OrderScreenParser.kt`（v0.2.2 修；京东等订单页）
  - `app/src/main/java/com/aiaccounting/domain/PaymentParser.kt`（通知文案；阿里/微信等）
- 通知 & 通知栏：
  - `app/src/main/java/com/aiaccounting/notify/PaymentNotificationService.kt`
  - `app/src/main/java/com/aiaccounting/notify/PendingNotifier.kt`
  - `app/src/main/java/com/aiaccounting/MainActivity.kt`（`EXTRA_OPEN_ENTRY` / `EXTRA_OPEN_INBOX`）
  - `app/src/main/AndroidManifest.xml`（`POST_NOTIFICATIONS` 等）、`app/src/main/res/drawable/ic_stat_pending.xml`

### 分类 & 数据
- `app/src/main/java/com/aiaccounting/data/SeedData.kt`（`entertainmentSubCategories` 新 7 个；总内置 15 一级 + 35 子 = 50）
- `app/src/main/java/com/aiaccounting/data/local/AppDatabase.kt`（version **6**，`MIGRATION_5_6`；之前迁移 1→2、2→3、3→4、4→5）
- `app/src/main/java/com/aiaccounting/data/local/Entities.kt`（`CategoryEntity.parentId`、`TransactionEntity`、`RawCaptureEntity`…）
- `app/src/main/java/com/aiaccounting/data/local/Daos.kt`
- `app/src/main/java/com/aiaccounting/data/AccountingRepository.kt`（addCapturedTransaction，resolveCategoryId，bill import 等）
- `app/src/main/java/com/aiaccounting/data/AutoSourceSettings.kt`（ACCESSIBILITY label 改成「读屏 / 截屏记账（下单即记）」）
- `app/src/main/java/com/aiaccounting/ui/entry/EntrySheet.kt`、`ui/settings/CategoryScreen.kt`、`CategoryViewModel.kt`、`ReportCalculator.kt`、`Tx.kt`（两级分类相关，早先 v0.2.1）
- `app/src/main/java/com/aiaccounting/ui/settings/SettingsScreen.kt`（自动记账说明补微信 OCR + 支付宝账单）
- `app/src/main/java/com/aiaccounting/ui/settings/HealthScreen.kt`（`HealthContent(now: Long = System.currentTimeMillis())` —— v0.2.4 为了快照确定性加；`ScreenshotTest` 固定 `now=1795524400000L` 得到「4 小时前」）
- `app/src/main/java/com/aiaccounting/data/HealthChecks.kt` —— 只读 Secure Setting，有盲区（见“坑”）

### 构建/依赖/资源/测试/文档
- `app/build.gradle.kts`：versionCode **7**，versionName **0.2.4**；`implementation(libs.mlkit.text.recognition.chinese)`
- `gradle/libs.versions.toml`：新增 `mlkitText = "16.0.1"`、`mlkit-text-recognition-chinese`
- `app/src/main/res/xml/accessibility_order_service.xml`：`android:canTakeScreenshot="true"`，`packageNames` 包含 9 个包（含 `com.eg.android.AlipayGphone`）
- 新增测试文件：
  - `app/src/androidTest/java/com/aiaccounting/ocr/ScreenTextRecognizerTest.kt`
  - `app/src/test/java/com/aiaccounting/domain/AlipayBillScreenParserTest.kt`
  - `app/src/test/java/com/aiaccounting/domain/AlipayBillCaptureGateTest.kt`
  - `app/src/test/java/com/aiaccounting/accessibility/AccessibilityPackageCoverageTest.kt`
  - `app/src/test/java/com/aiaccounting/domain/WeChatCaptureGateTest.kt`
  - 改过：`WeChatPayScreenParserTest.kt`、`PaymentParserTest.kt`、`SubCategoryTest.kt`、`ScreenshotTest.kt`
- 文档/截图：`README.md`、`docs/design.md`、`docs/screenshots/settings.png`、`docs/screenshots/health.png`、`app/src/test/snapshots/images/com.aiaccounting.ui_ScreenshotTest_settings_settings.png`、`..._health_health.png`
- `.gitignore` 忽略 `*.apk`、`app/schemas/`。根目录的 `AI-JiZhang-v0.2.4.apk` 是最终构建产物（Git 不跟踪），历史 APK 也在根目录（未跟踪）。`app/build` 产物不提交。
- 最近额外可参考：`app/src/test/java/...` 共 202 JVM 测试；`androidTest` 87 个（截至 2026-12-28）。

---

## 5. 关键技术决策（接手请保持）

1. **自动捕捉绝不直接入正式账本**：所有 `addCapturedTransaction` 写入 `PENDING`；用户确认后 `confirmTransaction` 才 `CONFIRMED`。新增来源也应遵守。
2. **不引入新 `TxSource` 枚举**：读屏/截图 OCR 复用 `NOTIFICATION`，避免改动 DB 枚举与 `findAutoDuplicate` 的 SQL；靠 `note` / `raw_captures.title` 前缀（`读屏：`、`截图 OCR：`）区分。
3. **微信不能用无障碍文本，也不绕过微信**：走 `AccessibilityService.takeScreenshot` + **设备端** ML Kit 中文 OCR。不保存截图、不上传图片；`raw_captures` 只留 OCR 文字（最多 400 字符）。ML Kit 每次会加载离线模型，首次较慢。
4. **OCR 只在少量时机触发**，不要改成每个 content-changed 都 OCR：微信只在遇到空白树时、窗口切换 + 其后 4.5 秒内的内容变化触发；用 CONFLATED channel，固定 500ms 防抖，1200ms 最小间隔，800ms 冷却；非微信/锁屏/屏幕关/切走后不跑。聊天和输入不持续 OCR。
5. **两次时间闸**：微信读屏/OCR 仅最近 **30 分钟**（成功页无时间用 now，>5min 未来拒绝）；支付宝账单详情仅最近 **24 小时**。目的是“翻旧账单不自动再入账”。这个和去重共同防重复：`tradeNo` → `ch:` + last8；`findAutoDuplicate` 金额 ±2h 的同来源记录。
6. **OCR 解析要按真实 ML Kit 输出适配**：两列错位（标签与值不相邻）、Unicode 负号、千分位、字间空格、标签误读（支付时闻）；不要再假设文本顺序同视觉顺序。
7. **`WATCHED_PACKAGES` 必须与无障碍 XML 的 `packageNames` 一致**；`AccessibilityPackageCoverageTest` 会阻止再次漏包。
8. **分类迁移只动「娱乐」的内置子分类**，保留「电影」id、「游戏」改名「电子游戏」保留 id；旧「旅行」只在无引用时删。不要用清理所有重复名称的方式；不要删除有流水的分类（repository `deleteCategory` 有保护）。
9. **测试数据不能污染真账**：截图 OCR 调试一度产生错误的 `PENDING`（id 82）与 capture（307），已手工删；最终 DB 状态：`transactions id=83` 是唯一 pending。以后在真机上测试 OCR 时，遇到旧账单会被时间闸拦住；不要为验证而临时放开时间闸后忘记恢复。
10. **快照确定性**：`HealthContent` 的 `now` 参数是为了避免 `relativeTime` 随系统日期改变快照；不要把默认参数改回去或忘了在 ScreenshotTest 固定 `now`。
11. **发布模式**：`assembleDebug` 产出只是 debug 签名（个人自用）。版本 bump → 通过 → commit → tag `vX.Y.Z` → 推送 main + tag → GitHub Release 标题 `AI 记账 vX.Y.Z` → 上传 `AI-JiZhang-vX.Y.Z.apk`（根目录复制改名）→ 更新 README/design/snapshot/docs。最新是 v0.2.4；HANDOFF 不要求发版。

---

## 6. 遇到的问题、根因与可能再踩的坑

### 已解决/已确认
- **微信 8.0.81 清空无障碍树**：服务端控制（相同版本不同账号可能状态不同）；`uiautomator` 也只看到一个空节点。无法靠读屏规则/权限修复。v0.2.3 已走截屏 OCR。
- **微信账单详情页加载是异步的**：窗口切换后 500ms 截到的是「加载中」；要到页面内容变化后再截。最初 worker 在冷却后把新请求 drain 掉，导致错过详情页，已修（冷却后保留最新请求）。
- **ML Kit 原始文本顺序与 UIAutomator DFS 不同**：服务 `collectTexts` 是 BFS，商户不是紧邻金额。支付宝商户靠 `联系商家` 下一行（BFS）也成功，再用「收款方全称」兜底。
- **微信 OCR 首次解析 tradeNo/时间失败**：交易单号在另一 block；支付时间被读成「支付时闻」；已加 `LONG_NUMBER`、`ANY_DATE_TIME` 兜底。真实测试的输出见 `WeChatPayScreenParserTest.ML Kit 真机输出`。
- **`WATCHED_PACKAGES` 漏支付宝**：症状是“无障碍看起来绑定、但支付宝页面完全没反应”；XML 有包名不代表代码会收。修后 `AccessibilityPackageCoverageTest` 失败保护。
- **服务假在线**：12-24 17:17 系统 `set debug app` 强停 App 后：
  - `dumpsys accessibility` `Bound services` 无本 App，`Crashed services` 含本 App；
  - `dumpsys notification` `enabled_notification_listeners` 仍含 Package，但 `Live notification listeners` 无；
  - secure settings 仍显示开启 → `HealthChecks.accessibilityEnabled` 只查 settings 会显示正常（**未修的盲区**）。
  - 恢复：重新 toggle 无障碍设置；`cmd notification allow_listener` 一次（重新给权限）→ Live。
- **每次 `adb install -r` 后**：无障碍 may remain bound，但**通知监听通常会不在 Live**（实测多次：安装后 `Live notification listeners` 从 11→10；调用 `cmd notification allow_listener com.aiaccounting/com.aiaccounting.notify.PaymentNotificationService` 后回到 11）。安装完必须做这一步；否则支付宝通知不会捕捉。安装也可能取消通知（pending inbox 通知）但 DB 的 pending 仍在，打开 App 会重新显示 reminder。
- **NotificationListener 补捞窗口只有 15 分钟**（`PaymentNotificationService.onListenerConnected`），所以重新允许权限后不会补回 10:28 的 143 通知；本次 143 是靠支付宝详情读屏补的，不是通知补捞。不要随意扩大窗口（可能补出大量旧的活跃通知/重复）。
- **京东订单页 Taro/webview**：无文本节点；目前只能账单导入或手动；不要重复尝试读屏。
- **测试数据丢失**：`connectedAndroidTest` 会卸载真机 App；两次丢真实数据（UID 变了、shared prefs 也清空），后用 WebDAV 恢复。Gradle `connected*AndroidTest` 已有 guard（非 emulator 设备则 fail），并且 `ADB_MDNS_AUTO_CONNECT=0` 防止真机自动重连。**不要把这当阻碍绕过**。
- **Android 17 Espresso**：`InputManager.getInstance()` 不存在，Compose UI 交互测试只能 emulator Android 14 `aiacc`。JVM + Paparazzi 仍可在真机相连时跑（不卸载）。
- **`adb` 无线链接易断**：手机当时是无线调试，IP/端口会变；用 `adb mdns services` 找 `adb-2b724b27-JPrAAt._adb-tls-connect._tcp`。2026-12-29 排查无声时没有 mDNS/ADB（无线调试未广播），只能用 PC 上 `小米互联服务` 的「妙享桌面」`MiScreenShare` 窗口模拟触控（`hyperConnect.exe` 的 UIA 树仅空壳，需要靠截图读数+坐标点击；不要依赖其 UIA 文本）。手机锁屏/亮屏、窗口焦点、坐标边框都可能影响。
- **Windows Git 推送失败**：`github.com` 有时直连超时（API 仍可通）。当时用 `curl -4 -v https://github.com` 看到可用 IP，通过
  `git -c http.version=HTTP/1.1 -c http.sslBackend=schannel -c http.curloptResolve=github.com:443:<ip> push origin main` 成功；`http.sslBackend` 在 Git for Windows 必须显式 `schannel`，否则报 Unsupported SSL backend openssl。IP 会变，用 curl 现查。FlClash 本地 7890 当时没有监听。GitHub Release/API（api.github.com）用 `git credential fill` 的 token 直接调用可通。
- **ADB pull DB 要连 `-wal/-shm` 一起**；`run-as cat databases/aiaccounting.db` 在 app 活跃时 WAL 可能未 checkpoint，单拉主 db 可能看不到最新行。改 DB 只能先 force-stop，不建议随便做本地 SQLite surgery（我们做过两次清理测试数据；正式数据别碰；要改应走 normal repository/UI）。
- **读屏 worker 不要在 `onCreate` 前/外做重操作**；OCR 异常用 `runCatching` 包住，避免服务崩溃被标 `Crashed services`。

### 未解决 / 待改进
1. **服务健康检查的盲区**（同上）：`HealthChecks.accessibilityEnabled`/`notificationListenerEnabled` 只看 Secure Settings；`Crashed services` / 离线时仍显示已开启；用户看不到“自动记账已停摆”。建议后续：用 `AccessibilityManager` 或 service 连接心跳/`NotificationListenerService.instance` 与否做真实检查；`requestRebind` 可用于 listener（仅在系统允许时）；无障碍若 crashed 只能引导用户去设置重新开关。不要假报绿。
2. **没有自动化覆盖 5→6 迁移**：本轮只真机验证（`user_version=6`、7 个娱乐子分类、旧数据仍在）。可加 Room migration test / 导出 schema（目前 `.gitignore` 忽略 `app/schemas`）。
3. **WeChat “支付成功”页（付款后立刻弹出的成功页）未用真钱端到端验证**；已验证的是账单详情页。若用户反馈仍漏，先看 `raw_captures`（应包含 `截图 OCR` / `微信截图（未解析）`）并按真实文案补。
4. **Alipay 自动分类未做**：界面 `categoryHint=运动户外` 仅写入 note；143 这条 pending 默认分类「其他」。确认后用户可改；以后可映射到「运动健身」或加商家规则。
5. **支付宝 24h 兜底可重复风险**：同时间窗口/不同支付单号同金额同商户可能被 `findAutoDuplicate` 合并（本来设计取舍）；以及手动补录近似时间（如 ±30 分钟）不在 auto 判重内，可能重复。不要盲目放宽到更久。
6. **Apk 约 61MB**：ML Kit 4 ABI 的 native 库。可以做 ABI split/只发 arm64（但 emulator 测试需要 x86_64，不要破坏）。
7. 用户 `README` 路线图未做：转账类型、收件箱批量操作、WorkManager 定时备份、账户余额/对账视图等。
8. 手机上的 143 pending 是否已经被用户确认在写本文件时未知（最后值 PENDING）；不要替用户确认。

---

## 7. 最后已知的真机 / 环境状态（截至 2026-12-28 20:00 ~ 12-29 19:25）

- 真机：Xiaomi 17 Pro（model `25098PN5AC`, device pandora），Android 17；包 `com.aiaccounting` v0.2.4 / versionCode 7；adb 无线序列形如 `adb-2b724b27-JPrAAt._adb-tls-connect._tcp`（会变）。2026-12-29 排查声时 ADB 不可达（无 mDNS 广播）；2027-01-02 写本文件时未重新确认设备连接。
- DB：`aiaccounting.db` user_version 6；`transactions` 70 条 = 69 CONFIRMED + 1 PENDING(id 83, 14300, 乐刻运动, occurredAt 1798424912000)；`categories` 50；`raw_captures` 292（最后 id 309 是支付宝账单 capture）。`transaction id=82` 和 capture 307 的调试垃圾已删。
- 权限（12-28 最终核对）：无障碍 Bound（`Service[label=AI 记账...]`，capabilities=129 含 takeScreenshot），`Crashed services:{}`；通知监听 Live（11 个 listeners 含我们）；`enabled_accessibility_services` 含 `com.aiaccounting/.accessibility.OrderAccessibilityService:com.mipay.wallet/com.google.android.accessibility.selecttospeak.SelectToSpeakService`。重装后需重新确认；权限状态可能被系统/用户改掉。
- 2026-12-29 19:23：手机勿扰模式已关；静音模式关；铃声/通知/闹钟音量正常；媒体音量约 25%；`跨设备通知` 未开启；其他互联功能保持原样。没有保存截图到仓库（只用于诊断）。
- 电脑：Windows，FlClash/小米互联服务 `hyperConnect.exe`（`C:\Program Files\MI\HyperConnect\2.0.6.644\hyperConnect.exe`）可能正在运行；`MiScreenShare.exe`（跨屏协作窗口）可能开着。`D:\tools\android-sdk\platform-tools\adb.exe`，emulator `D:\tools\android-sdk\emulator\emulator.exe`，AVD `aiacc`。文件系统路径、JDK `D:\tools\jdk-17.0.21.1+2`。
- 凭据：WebDAV/坚果云已在手机端配置；**不要把账号/应用密码写进仓库或 HANDOFF**。早期对话中曾出现过应用密码（建议用户轮换）。GitHub 凭据在 Windows Credential Manager（`git credential fill` 可拿到，不要打印/提交）。`local.properties` 含 SDK 路径，已被 gitignore，不要提交；勿提交 secrets。
- `HANDOFF.md` 是本轮新增的唯一文件；没有改应用代码/版本。之前的工作树是 clean，`main == origin/main` 在 6e6460a（加本文件前的状态）。

---

## 8. 下一步建议（按优先级）

**先做（P0）**
1. 读 `AGENTS.md`，`git status`/`git log -3` 确认状态；运行 `gradlew :app:testDebugUnitTest` 确认 202 绿。
2. 在动真机前确认 ADB 和两个服务状态；若 `Crashed services` 有本 App 或 Live listeners 没本 App，按第 9 节修复命令再操作。**绝不能在真机连着时跑仪器测试。**
3. 如果继续修“自动记账偶尔静默失效”：加真实服务连通检测/引导，解决 HealthChecks 假阳性；可考虑在 App 启动时调用 `NotificationListenerService.requestRebind`（需验证 API 效果，且不能篡改 settings）。

**接着（P1）**
4. 给 v5→v6 迁移加自动化测试；给新解析器加更多真实页面样本（尤其支付宝转账/退款/收入、微信成功页）。
5. 支付宝 `categoryHint` → 分类映射（运动户外 → 娱乐/运动健身等）或让 pending 默认带有提示；不要直接替用户确认。
6. 若用户反馈 143 未确认/分类不对，引导在待确认收件箱点 ✓（进正式账本后再编辑分类）。
7. 按 README「下一步」继续：转账类型 TRANSFER、收件箱批量操作、WorkManager 定时云备份、账户余额与对账视图。
8. 文档：README/design 的“现状”已写 v0.2.4；发新版时同步 bump、tag、Release、APK、截图（`recordPaparazziDebug` 后记得把 snapshot 复制到 `docs/screenshots/`）。

---

## 9. 常用命令 / 操作清单（PowerShell）

```powershell
# JDK + 构建/单测
$env:JAVA_HOME='D:\tools\jdk-17.0.21.1+2'
.\gradlew.bat :app:testDebugUnitTest --console=plain
.\gradlew.bat :app:recordPaparazziDebug --console=plain   # 会更新 app/src/test/snapshots
# 装到真机
.\gradlew.bat :app:assembleDebug --console=plain
adb install -r app\build\outputs\apk\debug\app-debug.apk

# 真机服务状态
adb shell dumpsys accessibility | Select-String -Pattern 'Bound services|Crashed services|Service\[label=AI 记账'
adb shell settings get secure enabled_accessibility_services
adb shell dumpsys notification --noredact   # 搜索 Live notification listeners 是否含 com.aiaccounting

# 安装 APK 后：通知监听通常需要重新允许；无障碍如不 Bound 需 toggle
adb shell cmd notification allow_listener com.aiaccounting/com.aiaccounting.notify.PaymentNotificationService
# 若无障碍已在 enabled_accessibility_services 里却被标 Crashed：先只保留已有的小米钱包服务值再写回，触发重新绑定
$other='com.mipay.wallet/com.google.android.accessibility.selecttospeak.SelectToSpeakService'
$both="com.aiaccounting/.accessibility.OrderAccessibilityService:$other"
adb shell settings put secure enabled_accessibility_services $other
Start-Sleep -Milliseconds 700
adb shell settings put secure enabled_accessibility_services $both
adb shell settings put secure accessibility_enabled 1

# 看真机 DB（WAL/SHM 一起拉；只读分析）
adb exec-out run-as com.aiaccounting cat databases/aiaccounting.db > $env:TEMP\aiacc.db
adb exec-out run-as com.aiaccounting cat databases/aiaccounting.db-wal > $env:TEMP\aiacc.db-wal
adb exec-out run-as com.aiaccounting cat databases/aiaccounting.db-shm > $env:TEMP\aiacc.db-shm

# 仪器测试：先在真机断开无线 ADB，再设 ADB_MDNS_AUTO_CONNECT=0 关掉自动重连，起模拟器
adb disconnect
$env:ADB_MDNS_AUTO_CONNECT='0'; adb kill-server; adb start-server
Start-Process 'D:\tools\android-sdk\emulator\emulator.exe' -ArgumentList @('-avd','aiacc','-no-snapshot-load')
# 等 adb devices 出现 emulator-5554、sys.boot_completed=1
.\gradlew.bat :app:connectedDebugAndroidTest --console=plain
adb -s emulator-5554 emu kill
adb kill-server; Remove-Item Env:ADB_MDNS_AUTO_CONNECT; adb start-server   # 等手机 mDNS 自动重连
```

- 发版：改 `app/build.gradle.kts` versionCode/versionName → `ScreenshotTest.versionName` + `recordPaparazziDebug` → 更新 docs screenshots → 完整测试 → commit → tag -a → push main + tag → GitHub API 创建 release（name=`AI 记账 vX.Y.Z`）→ 上传根目录 `AI-JiZhang-vX.Y.Z.apk`（`application/vnd.android.package-archive`）。推送若 github.com 超时用前文 curloptResolve 方案；token 用 `git credential fill`，不要输出/写入文件。
- 小米互联 / 妙享桌面：`cua.getCapabilities()`，`cua.listApps()` 里 `hyperConnect.exe` 是 Electron 主窗（UIA 只有一个 Other 元素，要看 screenshot），点击「妙享桌面」会启动 `MiScreenShare.exe` 窗口「跨屏协作」；该窗口要取得前台/焦点后鼠标拖拽才能操作手机（`app.activate` 可能被 Windows 拒绝，需让用户 click 窗口）；或等无线 ADB 恢复后用 adb。CUA 操作手机时坐标以该窗口截图 475x1146 为准。

## 10. 参考

- 仓库 README：`README.md`；设计：`docs/design.md`；范围：`docs/mvp-scope.md`
- 微信 8.0.81 说明：<https://docs.qianjiapp.com/blogs/wechat_8081_auto_record.html>
- Tally 同现象：<https://github.com/cypressincloud/Tally/issues/20>
- Releases：<https://github.com/CoderHuangzx/aiaccounting/releases>
