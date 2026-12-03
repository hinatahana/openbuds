# 素材与第三方来源（CREDITS）

本项目的**代码**以 GPL-3.0 授权；**界面上的角色素材**不适用 GPL，按下面的第三方协议单独授权。

---

## 一、角色素材（hero_*.webp、启动图标）

界面与图标里的 Q 版鲸鱼娘形象，版权链条如下：

| 环节 | 作者 | 出处 | 授权 |
|---|---|---|---|
| 原创角色「**溟月**」（蓝色渐变长发、鲸类头鳍、鲸尾） | B 站 UP 主 **上善无形** | 2025-06 以 AI 创作并公开 | **CC BY-NC-SA 4.0** |
| 女仆鲸鱼娘（深蓝白女仆装 + DeepSeek 元素） | B 站 UP 主 **ZipZipPipe** | 2026-04 在溟月基础上用 GPT Image 生成 | 同上（溟月之衍生） |
| 本项目使用的 Q 版变体（`hero_anc/off/trans`、`ic_launcher_foreground`） | 本项目作者，在上述二创基础上用 GPT 再次生成 | 2026-12 | 同上（衍生作品，须相同方式共享） |

因此这部分素材遵循 [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/deed.zh)：

- **署名**：保留本节署名与链接，不得删除或隐匿；
- **非商业**：不得用于商业目的 —— 本项目**不收费、不挂广告、不出付费版**；
- **相同方式共享**：基于这些素材的修改版，必须以同样的 CC BY-NC-SA 4.0 发布。

如果你想在自己的项目里用这套图，请自行遵守上述条款；想商用请换成你自己的素材。

> 相关先例：GitHub 上的 `dsh-whale-desktop-launcher` 也是「素材 CC BY-NC-SA 4.0 + 代码 MIT」分开声明。

---

## 二、协议的参考来源

蓝牙命令码表来自对这些公开项目的阅读，以及在一台 LINKLIKE Halo 一代上的实测。
本项目是独立实现，未复制它们的源码；协议事实（帧格式、命令码、取值）本身不受著作权保护。

| 项目 | 授权 | 我们参考了什么 |
|---|---|---|
| [MrSpy00/QCYbutMOD](https://github.com/MrSpy00/QCYbutMOD) | MIT | WuQi/QCY 公版的命令码与取值表（其反编译自官方 `com.qcymall.qcylibrary`） |
| [sirix12/SoundPeats-Mini-Pro-Hs-Controller](https://github.com/sirix12/SoundPeats-Mini-Pro-Hs-Controller) | **无 license**（保留所有权利） | 仅参考 7 段 PEQ 的帧结构事实，未使用其代码 |
| [timschneeb/GalaxyBudsClient](https://github.com/timschneeb/GalaxyBudsClient) | GPL-3.0 | 仅作为「RFCOMM/SPP 通道可行性」的参考，未使用其代码 |
| [Omega-Destroyer/PairFree](https://github.com/Omega-Destroyer/PairFree) | GPL-3.0 | 多品牌档案化的思路参考，未使用其代码 |

---

## 三、商标声明

本项目为**非官方**项目，与 LINKLIKE、QCY、SoundPEATS 等厂商无任何关联，未获其授权或背书。
文中出现的品牌与型号名称仅用于说明兼容性（描述性使用），相关商标归各自所有者所有。
