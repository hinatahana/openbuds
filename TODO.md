# TODO · 2026-12-04 待办（已全部完成 ✅）

> 来源：2026-12-03 02:17 主人睡前口述，原 4 项，其中「模式大卡加描边」已由主人取消。
> 完成于 0.14.1 / versionCode 19（2026-12-03 11:45），详见 CHANGELOG。

## ✅ 1. 浅色模式下「低 / 中 / 高」强度行太淡，看不清

- **位置**：`MainActivity.kt` → `ModeCard()` 里 `if (ble.ancMode == 1)` 那一段。
- **现状**：未选中文字用 `cs.onPrimaryContainer.copy(alpha = .68f)`，浅色下是
  `#001D36` 68% 压在 `primaryContainer #D1E4FF` 上，对比不足；选中态
  `secondaryContainer #D7E3F7` 配 `primary #0061A4` 也偏灰。
- **改法方向**：
  - 未选中提到 `alpha = .82f` 或直接用 `onPrimaryContainer`；
  - 选中态底色换成更实的 `secondaryContainer`（或 `primary.copy(alpha=.14f)`）+ `primary` 文字加粗；
  - 顺带检查 `弱/中/强` 三个胶囊的点击区是否 ≥ 40dp。
- **验收**：浅色下不加放大镜也能一眼读出三个档位。

## ✅ 2. 音效（EQ）页 UI 与主界面不统一

- **位置**：`MainActivity.kt` → `EqScreen()`。
- **要统一的地方**：
  - 卡片圆角 / 描边 / 内边距对齐首页（24dp 圆角 + 1dp `outlineVariant` 描边 + 20dp 内距）；
  - 预设按钮与模式卡的胶囊风格一致；
  - 10 段滑块行的频率标签、数值对齐方式统一；
  - 返回按钮与「更多」页标题区风格一致。
- **验收**：截图放一起看不出是两个页面的设计语言。

## ✅ 3. 「设备信息」从首页迁到「更多」页

- **位置**：`HomeScreen()` 功能列表第三项 `ListRow(title = "设备信息", sub = "固件 ...")`。
- **迁到**：`DevScreen()`（更多页），建议放在 GATT 卡上方或下方作为独立卡片，
  保留固件号展示 + 后续可扩展（MAC、协议版本、GATT 行数）。
- **副作用**：首页列表会少一项，注意 **不要重新引入滚动**（首页现在是整页不滚、一屏装下，
  删掉一项后 `Spacer(weight(1f))` 会把提示推到更底部，需要复查间距是否变松）。

---

## 附：本轮已解决但容易复发的点

- 首页整页不滚动 → 任何新增区块都要先算高度，别再加回 `verticalScroll`。
- 角色图**不要**用 `weight(1f)` 吸收剩余空间（未连接时会被压成一条）。
- 连接 UI 已收进弹窗（`ScanDialog`，底部卡片形态），首页不再为未连接占位。
- 真机安装走 `adb push` + `pm install -r`，`adb install` 会被 vivo 确认框卡死。
- 模拟器调动画前必须把 `animator_duration_scale` 置 1，否则动画瞬切。
