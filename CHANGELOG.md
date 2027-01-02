# 更新日志 / Changelog

## 1.0.10

- 针对超大型殖民地和复杂寻路条件做了优化，避免商队永久卡死，并修改了一部分文本表述。
- 商队去程原地停留超过 3 秒会重新寻路；再次停留超过 3 秒会沿线传送到 4–16 格内最近的合法位置并提示卡死，避免商队被建筑或道路长期卡住。
- 若 1 游戏日（20 分钟）内仍未到达寻路目标，商队会取消当前未完成的交易任务并返回商队驻地，同时发送“迷失了方向”的提示。
- 商队接管的请求备货完成时，会重新发送出发摘要：“[商队名]的下次交易将购入[请求发起方]求购的[数量]个[物品]。”商队名优先使用驻地自定义名称，否则按编号显示。
- 回归摘要支持自定义商队名，并隐藏为 0 的消耗、患病与饥饿条目；去除请求接手、完成与回归摘要中的【】括号；全部玩家可见提示统一为灰色。
- 同一殖民地内的多条商队现在可在地图上同时显示各自位置；修复商队在殖民地内出发时被误判为穿越殖民地的短循环。
- 移除了所有测试探针日志。

**English / 英文版**

- Optimized handling for very large colonies and complex pathfinding conditions to prevent caravans from getting permanently stuck, and updated some text wording.
- On the outbound trip, a caravan that stays in place for more than 3 seconds recalculates its path; if it remains stuck for another 3 seconds, it is teleported along the route to the nearest valid position within 4–16 blocks and a stuck notification is shown, preventing the caravan from being blocked by buildings or roads for long periods.
- If a pathfinding target is still unreachable after one in-game day (20 minutes), the caravan cancels the unfinished trade tasks for the current trip, returns to its caravan post, and shows a "got lost" notification.
- When supplies for a request taken over by a caravan are ready, a departure summary is now sent: "[Caravan name]'s next trade will purchase [quantity] [item](s) requested by [requester]." The caravan name uses the post's custom name if set, otherwise a numbered name.
- The return summary now uses the caravan's custom name and hides zero-value consumption, illness, and hunger entries. Brackets were removed from the request-accepted, request-completed, and return summary messages, and all player-facing messages are now grey.
- Multiple caravans in the same colony can now be shown on the map simultaneously, and the short loop where a caravan departing inside the colony was mistaken for crossing the colony has been fixed.
- Removed all test probe logging.

## 1.0.9

- 解决了一个致命问题，可能在处理复数出售品的单条交易时导致游戏无法继续。
- 请求系统 GUI 中的商队交易行现在会显示该笔交易的全部成本和出售品图标（例如“绿宝石 + 书 → 附魔书”），不再只显示第一个成本物品。

**English / 英文版**

- Fixed a critical issue that could prevent the game from continuing when handling a single trade with multiple sell items.
- The Caravan Trade row in the request system GUI now displays all cost items and the sold item of the trade (for example, "emerald + book → enchanted book") instead of only the first cost item.

## 1.0.8

- 重构商队接管请求流程：商队现在只作为保底，在请求下放到玩家解析方后才接手；优先交易缺少的配方材料，如无可交易材料再交易成品；交易完成后通过 MineColonies 原生 Delivery 请求链交付并完成，修复了与 Tweaks 大学研究费用请求等自定义请求链的兼容问题；旧版本遗留的商队交易标记请求会在加载后自动清理。商队接管的交易会以请求树子节点显示：商队交易订单（成本→产出图标与角标）、成本物品请求及其原生交货请求。
- 商队每次出行会合并同一种物品的多个接管请求：按未满足计划汇总交易副本数，并受对应村民报价一次补货额度（maxUses）限制，尽量用满一次行程的交易限额，而不再只处理第一条请求。
- 修复携带附魔书等带数据组件物品的商队交易在保存殖民地时抛出“无法访问附魔注册表”错误、导致殖民地数据无法写入的问题：行程交易 NBT 编解码改为使用带注册表上下文的 ops。
- 修复商队小屋“日志”页遇到多成本交易（如附魔书交易的“绿宝石 + 书”）时客户端同步解码错位、反复提示“商队小屋信息无法读取”的问题。

**English / 英文版**

- Refactored the caravan request takeover flow: the caravan is now only a fallback and takes over after a request has been passed to the player resolver. It prioritises trading missing recipe ingredients, falls back to trading the finished product only when no ingredient is tradable, and completes requests through MineColonies' native Delivery request chain. This fixes compatibility with custom request chains such as Tweaks' university research-cost requests. Legacy caravan trade marker requests from older versions are cleaned up automatically on load. Caravan takeovers are now visualised in the request tree with native child requests: a Caravan Trade order (cost→result icons and badges), cost item requests, and their native delivery requests.
- Each caravan trip now handles multiple takeovers for the same item together: the required trade copies of all unsatisfied plans are combined and capped by the villager offer's per-restock quota (maxUses), so a trip uses its full trade limit instead of stopping after the first request.
- Fixed colony saves failing with an enchantment-registry access error when a caravan trip contained enchanted books or other items with data components: trip-trade NBT encoding/decoding now uses registry-aware ops.
- Fixed the caravan hut "Log" tab failing to decode on the client for multi-cost trades (such as the enchanted-book trade "emerald + book"), which caused repeated "unable to read caravan hut information" errors.

## 1.0.7

- 修复了一个致命bug，可能导致商队寻路时卡死（尤其是在大规模殖民地中）。

**English / 英文版**

- Fixed a critical bug that could cause caravans to get stuck while pathfinding (especially in large colonies).

## 1.0.6

- 新增拜占庭风格商队小屋，并调整了蓝图的文件结构。对于旧存档，会自动检测并修复存档中已存在的蓝图。
- 新增 Diorama 地图联动机制，现在在 Diorama 地图上也可以实时看到商队的位置。
- 优化了补给请求机制，现在不应当出现异常数量的商队补给请求；同时在备货完成但补给不够无法出发时，会发出文字提示。

**English / 英文版**

- Added Byzantine-style caravan huts and reorganised the blueprint file structure. Existing blueprints in old saves are detected and repaired automatically.
- Added Diorama map integration: the caravan's position can now be seen on the Diorama map in real time.
- Improved the supply request system so abnormal amounts of supply requests should no longer occur; a chat message is now shown when preparation is complete but the caravan cannot depart due to insufficient supplies.

## 1.0.5

- **兼容 MineColonies 1.1.1420 的饱食度上限改动**：MineColonies 把市民饱食度上限
  从 `20` 提到 `60`（`ICitizenData.MAX_SATURATION`），同时大幅上调了食物的饱食度回复量。
  商队原先写死的进食阈值（低于 `6` 触发、吃到 `18`）在新体系下含义改变，现统一改为
  **按"有效饱食度上限"等比换算**，保持旧版"上限 30% 触发、吃到上限 90%"的手感：
  - **未安装 PathingEdition**：有效上限 = 运行期读到的 `ICitizenData.MAX_SATURATION`
    （1.1.1420 为 60 → 低于 18 触发、吃到 54）。
  - **已安装 PathingEdition**：它会用 `CitizenDataMixinForLeisure` 覆写 `increaseSaturation`，
    真实上限变成它自己的 `PathingConfig.maxSaturation` 配置（默认 40，范围 10~100）。
    此时**跟随该配置**换算（默认 40 → 低于 12 触发、吃到 36），
    并把 `maxSaturation` 调到 60 时即与本体行为一致。读取失败时退回其默认值 40。
  - `MAX_SATURATION` 与 `PathingConfig.maxSaturation` 均通过反射在运行期读取，
    避免按 1.1.1285 编译时把旧值 `20` 内联进字节码而失效。
- 核查结论：caravan 引用的 131 个 MineColonies 类在 1.1.1420 中**全部存在**，
  mixin 目标方法（`tick`/`decide`/`shouldSleep`/`inCombat`/`getTaskReferencePoint`/
  `updateJobPage`）签名未变，无需反射兼容改动。

**English / 英文版**

- Adapted to MineColonies' new citizen saturation changes.
- When Pathfinding Edition is installed, its modified saturation system is used.
- Feeding thresholds are derived from the effective saturation cap (30% to trigger eating, 90% to stop), and follow Pathfinding Edition's `maxSaturation` config when that mod is present.
- Verification: all 131 MineColonies classes referenced by this mod still exist in 1.1.1420, and no mixin target method signature changed.

## 1.0.4

- **新增设置项**：`config/caravan-server.toml` 中的 `maxSelectionsPerLevel`（服务端设置，默认 `4`），
  即"每级小屋可启用的交易数量"。单个小屋的上限 = 该数值 × 小屋等级，因此默认 5 级小屋可启用 20 个交易。
  接受任意非负整数，`0` 表示无限制。使用标准 NeoForge 配置体系，可直接在游戏内用 Configured 修改，改完即时生效。
  - 类型为 `SERVER`（而非 `CLIENT`）：交易上限是玩法规则，必须由服务端裁定；
    SERVER 配置在多人服务器上会由服务端同步给客户端，界面显示与实际校验始终一致。
  - 原硬编码上限"小屋等级 × 2"（5 级 = 10 个）已改为读取该设置项。
  - 把设置调小**不会取消任何已启用的交易**，只阻止启用新交易；需玩家手动关闭到低于上限后才能再开新的。
- **GUI 提示**：交易达到上限、启用按钮置灰时，悬停会显示提示"可启用交易数量达到上限"（中英文本地化）。

## 1.0.3

- 修复致命崩溃：MineColonies 新版把 `createPickupRequest(int)` 改为 `createPickupRequest(int, boolean)`，旧签名调用会在商队交易完成返回小屋时抛 `NoSuchMethodError`（属 Error，旧 try/catch 拦不住）并击穿服务端线程；现按运行时实际存在的重载调用，同时兼容 1.1.1285 与 1.1.1403+。
- **依赖范围回落**：`neoforge.mods.toml` 里 structurize 的下限由 `1.0.832-1.21.1` 回落到 **1.0.2 的水平 `1.0.810-1.21.1-snapshot`**，不再因 1.0.3 抬高下限而把旧版 Structurize 整合包挡在门外。
  - 安全性依据：逐字节码核对确认本模组**不引用任何 `com.ldtteam.structurize` 类**（只用配方里的 `structurize:sceptergold` 物品 ID 与蓝图包声明），且 1.0.2 与 1.0.3 的外部类引用集合**完全一致**（各 160 项，逐项无差异），故降低下限不会引入 `NoSuchMethodError` 之类的运行期风险。
  - 其余依赖范围与 1.0.2 逐项比对后**无变化**：minecolonies `[1.1.1285-1.21.1,)`、blockui `[1.0.199-1.21.1-snapshot,)`、domum_ornamentum `[1.0.223-snapshot,)`、neoforge `[21.1.235,22.0.0)`。
- 构建脚本不再硬编码实例内 `F:/MC/.../structurize-1.0.832-1.21.1.jar` 绝对路径：该 jar 已复制到项目的 `参考/` 目录并作为编译期依赖引用，与 minecolonies 参考依赖同一套做法，换机器/换工作区都能直接编译。
  - 编译期仍用 1.0.832 而不是回退到 1.0.2 时代的 `com.ldtteam:structurize:1.21.1-1.0.746-beta`：后者是已知在专用服务器上会崩的旧 beta（见下方 1.0.3 首条修复上下文），回退它会让构建脚本重新依赖一个有问题的构件；而**运行期下限**（mods.toml 声明的 `[1.0.810-1.21.1-snapshot,)`）已按 1.0.2 水平回落，用户实际用哪个 Structurize 版本不受影响。

## 1.0.2

- 新增【商队小屋】工作台合成配方：任意木板 + 建筑工具（Structurize）+ 绿宝石，图案 PBP/PEP/PPP。

## 1.0.1

- 新增【商队小屋】工作台合成配方：任意木板 + 建筑工具（Structurize）+ 绿宝石，图案 PBP/PEP/PPP。
- 正式更名：Minecolonies Caravans / 模拟殖民地商队附属。
- 清理开发期诊断日志、调试命令与冗余注释；更新作者信息与展示名称。
- Renamed to Minecolonies Caravans; removed development diagnostics and stale notes.

## 1.0.0

- 正式版本发布。首个稳定版本，包含商队小屋、交易列表、模拟旅行、请求系统联动、商队护卫与旅行地图联动等全部功能。
- First stable release.
