<p align="center">
  <img src="docs/icon.svg" width="92" alt="GVoice Air 图标">
</p>
<h1 align="center">GVoice Air</h1>
<p align="center">面向全品牌 Android（Android 8.0 – 17）的轻量级免 Root / Root 多 AI 语音快捷唤起、官方助手拦截与无障碍保活工具。</p>
<p align="center">
  <a href="https://github.com/ken-0819/GVoice-Air/releases/latest"><img alt="最新版本" src="https://img.shields.io/github/v/release/ken-0819/GVoice-Air?style=flat-square&amp;color=0071E3"></a>
  <img alt="Android 8.0 - 17" src="https://img.shields.io/badge/Android-8.0%20--%2017-1E8E3E?style=flat-square">
  <img alt="APK 体积" src="https://img.shields.io/badge/APK-~261%20KB-1A1D26?style=flat-square">
  <a href="LICENSE"><img alt="Apache 2.0" src="https://img.shields.io/badge/License-Apache--2.0-5D6472?style=flat-square"></a>
</p>
<p align="center">
  <a href="https://github.com/ken-0819/GVoice-Air/releases/download/v2.0.3/GVoice-Air-2.0.3.apk"><strong>下载 v2.0.3 APK</strong></a> ·
  <a href="https://github.com/ken-0819/GVoice-Air/releases">全部版本</a> ·
  <a href="https://github.com/ken-0819/GVoice-Air/issues">反馈问题</a>
</p>

## 为什么做 GVoice Air

在国产 Android 系统（OriginOS、HyperOS、ColorOS、HarmonyOS / MagicOS 等）上，长按电源键通常被锁死在厂商自带语音助手（蓝心小V、小爱同学、小布、YOYO、小艺等），很难像海外机一样顺手唤起 **Google 语音 / Gemini 浮层**、**圈选搜索（Circle to Search）** 或 **ChatGPT 悬浮语音球**。

**GVoice Air** 采用纯 Java 原生自绘界面，零第三方 UI 框架依赖，安装包仅约 **261 KB**。它既可以在**免 Root + 无线调试（Shizuku）**下直接打通默认数字助理、双悬浮语音球热切与实体音量键无冲突唤起，也提供可选的 **Root 系统层模式**，让已 Root 设备从系统层一步到位修改电源键与默认助理。

---

## 核心功能

### 1. 多 AI 快捷唤起与双悬浮球热切
- **Google 语音 / Gemini 浮层**：四层自动降级触发引擎（`VIS 原生直调（含后台冷启动重绑退避重试）` → `VIS Shizuku 代理` → `KEYCODE_ASSIST 219` → `Google Voice / Gemini Direct Intent`）。
- **Google 圈选搜索（Circle to Search）**：Android 15–17 具备 UID 0 时优先走原生 `CSService (ContextualSearchManager)` 免切默认助理直通（支持 5 秒临时目标包覆写），其余场景无缝走 `VIS omni.entry_point=1`（含重绑重试）并兜底 Google Lens。
- **ChatGPT 透明悬浮语音球热切**：授权 Shizuku 或 Root 时，触发「ChatGPT 语音」自动毫秒级热切系统默认数字助理至 ChatGPT 并弹出悬浮语音球；下次唤起 Google 语音或圈选搜索时自动无感切回 Google，无需手动反复切换。
- **Muse 语音对话**　优先打开 Muse 原生小窗。小窗初始可能处于听写模式，无障碍已连接时，GVoice Air 会尝试点击「发起语音通话」。如果系统受理了请求但没有显示小窗，则尝试从 Muse 主界面发起通话。每次唤醒最多点击一次通话入口，只有检测到通话控件或连接状态才会显示成功。
- **OriginOS 7 上的 Muse 小窗**　如果点击「Muse 语音」只能打开全屏通话，可在「系统设置 → 应用管理 → Muse → 权限 → 所有权限」检查「后台弹出界面」。允许后 Muse 可以从后台打开页面，请按需开启。实测机型只需此项即可显示小窗，「悬浮窗」保持关闭。若喊「小 V 小 V」没有转接，请在 GVoice Air 中确认「自动检测并拦截」和「悬浮语音窗深度扫描」均已开启。
- **锁屏时保留系统助手**　当替换目标为「Muse 语音」时，息屏或锁屏下喊「小 V 小 V」由小 V 响应。解锁后，GVoice Air 会跳过锁屏期间已出现的面板。需要 Muse 通话时，请重新唤醒一次。
- **扩展多 AI 生态**：内置支持 **Meta Muse、Claude、DeepSeek、Grok、豆包 / 小豆、Operit AI、Kimi、Perplexity、通义千问 / Qwen、腾讯元宝、Microsoft Copilot**，并在后台唤起时自动走 Root / Shizuku `am start` 与 Android 14–17 BAL 放行。
- **全局联动**：顶部默认 AI 切换后，主界面快捷按钮、官方助手拦截目标、实体音量键手势与系统控制中心快捷磁贴自动同步。

#### 使用应用内语音通话

在首页的「查看全部模型」里选择下列目标，原有的「ChatGPT 语音对话」和「Google 语音 / Gemini 浮层」仍可单独使用。

| 新目标 | 使用前请确认 |
| --- | --- |
| ChatGPT 后台语音 | 在 ChatGPT「设置 → 语音」开启「后台对话」。可选择留在应用、直接后台或悬浮球。 |
| Gemini Live | 安装 Gemini，并将 Google 设为系统默认助理以使用原生浮层。允许 Google 的通知和 Gemini Live 通知分类。 |

两个入口均保留当前系统默认助理。解锁后触发时，无障碍服务只尝试点击一次匹配的入口。未开启无障碍或界面语言、布局不匹配时，请在应用中手动点「开始语音对话」或「打开 Gemini Live」。

**ChatGPT** 在「默认 AI 模型」中选「ChatGPT 后台语音」。先在 ChatGPT 内完成登录和麦克风授权，开启「后台对话」。

- 「悬浮球」在接通后显示可拖动的球。点按返回通话，长按只隐藏球。请在 ChatGPT 中结束通话。「直接后台」不显示球。
- Android 14 及以上的后台模式需要主用户、无障碍、ADB 模式的 Shizuku 和支持独立焦点的设备。GVoice 使用临时副屏打开 ChatGPT，只操作本次请求的语音按钮，接通或超时后释放副屏。副屏不镜像主屏，也不读取画面。唤醒助手和桌面快捷方式自身仍可能短暂改变输入焦点。
- 缺少权限、已有通话或系统不支持时，后台模式不会再尝试打开主屏上的 ChatGPT。选「留在应用」可从主界面启动。Android 13 使用打开应用再切回原任务的兼容方式。
- Android 14 及以上可单独打开「通话时请求共享屏幕」。该开关默认关闭，不影响 Gemini Live。仅当「ChatGPT 后台语音」是当前目标且本次唤醒刚刚接通时，才会尝试打开「＋ → 共享屏幕」。未匹配到当前客户端菜单时，仍可手动发起共享。
- Android 每次都会要求确认。开启共享请求后，GVoice 先在后台接通，再短暂显示 ChatGPT，让它从主屏发起请求。请先收起敏感内容。若系统提供范围选择，可选「整个屏幕」或单个应用。后台模式会尝试在确认或取消后回到原应用，如果你已经切走则保留当前操作。取消共享不挂断语音。

**Gemini Live** 优先使用 Google 原生浮层。「共享整个屏幕」默认开启，唤醒时请求「与 Live 功能共享屏幕」。共享会包含切换后的应用及可能出现的通知，请先检查屏幕内容，再亲自在 Android 授权页确认。关闭此开关时，只选择「打开 Gemini Live」。若浮层正在听写，会等通话按钮出现。不同客户端和当前应用可能提供不同的按钮，缺少共享入口时可从 Live 的「＋」手动共享。浮层不可用时会尝试打开 Gemini 应用。

GVoice Air 不点击系统授权按钮，不替用户选择共享范围，也不接收屏幕画面或通话音频。

### 2. 语音唤醒拦截（借道国产语音助手）与可选 Root 系统层模式
- **管理拦截规则**　在「语音唤醒 · 国产助手拦截」卡片中，分别打开「管理语音规则」或「管理圈选规则」。可手动输入应用包名，也可在 15 秒捕捉后直接添加或删除对应的自定义规则。内置规则支持停用和恢复。删除一条规则不会卸载应用，也不会影响同一包的另一类规则。要重新启用已删除的包，可再次捕捉或输入包名。
- **国产圈选自动换谷歌圈选**：当默认 AI 设为 Google / Gemini 时，触发本机自带圈选/识屏（小V圈搜、超级小爱圈屏/传送门、小布识屏、智慧识屏、YOYO 识屏等）自动退掉国产遮罩并无缝切换为 Google 圈选搜索（内置防正常截屏/录屏误触，支持 15 秒自定义捕捉录入）。
- **语音唤醒 & 官方助手自动拦截（无需音量键）**：自动识别本机 ROM 唤醒词（小V小V / 小爱同学 / 小布小布 / 你好 YOYO / 小艺小艺等）与官方助手包名，结合悬浮语音窗口深度扫描（`TYPE_WINDOWS_CHANGED` + InteractiveWindows）在喊出国产语音助手或长按电源键的瞬间自动退窗、抢占瞬时音频焦点释放麦克风（支持 Shizuku / Root `force-stop` 秒清占麦与闪屏），随即无感转接首选 AI；支持 15 秒语音唤醒/电源键窗口自动捕捉。
- **Root 模式（可选，支持 Magisk / KernelSU / APatch）**：
  - 实时三格诊断仪表条（提权通道 / 电源键策略 / 系统快照）与一键 `su` 自检；
  - 支持自由选择长按电源键策略（`直唤默认 AI` 或 `仅改默认助理、保留原厂电源键`），UID 0 直接写入 `ROLE_ASSISTANT`、`assistant` / `voice_interaction_service` 及各品牌电源键配置；
  - 可逆冻结 / 恢复本机自带官方语音助手（仅使用 `pm disable-user`，不删包、不触碰底层系统 AI 引擎）；
  - 首次修改前自动备份系统原始键值，支持随时一键无损还原。

### 3. 原生放行实体按键手势与全品牌 150 级音量精准还原
- **点按 100% 原生放行 + 唤起自动精准还原**：普通点按音量上/下键始终 100% 原生放行（Android 8–17 绝不失效）；触发 AI 与松手后通过多拍异步精准还原（全面适配 OriginOS / HyperOS / ColorOS 150 级精细音量，支持 Shizuku / Root 兜底还原）自动把音量静默恢复至按下前原值，绝不干扰静音/震动状态。
- **5 组独立手势**：支持「同时按音量±」「长按音量+」「长按音量-」「双击音量+」「双击音量-」，关闭总开关后自动收起分项并将音量键完全交还系统。
- **全品牌自动识别与避让**：自动识别息屏快拍/手电筒、电源+音量- 截屏、锁屏、相机快门、来电/通话与媒体播放场景并自动避让。

### 4. 后台隐身卡片与无障碍掉线自动守护
- **最近任务隐身**：支持 `setExcludeFromRecents`，让应用从多任务卡片消失，一键清理后台也不会误杀进程。
- **静音最小化前台保活**：采用 Android 14–17 规范的 `specialUse` 前台服务提升进程保活权重，支持开机与覆盖更新后自动恢复。
- **无障碍自动拉回**：声明 `android:isAccessibilityTool="true"` 并监听 `ENABLED_ACCESSIBILITY_SERVICES` 变化，系统悄悄关闭无障碍后通过持久 `WRITE_SECURE_SETTINGS` / Shizuku / Root 自动拉回（内置 15 秒 4 次防死循环熔断与自身写入防抖）。

### 5. 高定中性光学玻璃外观与内置更新
- 亮/暗色自适应中性光学玻璃界面，支持「**磨砂玻璃（默认 65%）**」与「**液态玻璃（默认 72%）**」双模式独立记忆强度调节。
- 内置 24×24 自绘矢量图标引擎与底部水滴玻璃导航栏，双页采用协同物理交错滑入，二级页采用 iOS 风格推入视差转场。
- 内置 GitHub Releases API + Web 重定向双通道自动检查更新与实时诊断日志（均收纳于设置页二级菜单）。

---

## 通道能力对比

| 功能能力 | 纯免 Root | 免 Root + Shizuku | Root 模式（UID 0） |
| --- | :---: | :---: | :---: |
| 快捷唤起主流 AI / 控制中心磁贴 | ✓ | ✓ | ✓ |
| 实体音量键原生放行长按 / 双击触发 | ✓ | ✓ | ✓ |
| 官方语音助手弹出拦截替换 | ✓ | ✓（支持 force-stop 减闪屏） | ✓（支持可逆冻结官方助手） |
| 一键设置默认数字助理（Google / ChatGPT） | 手动跳转设置页 | ✓（无线调试一键写入） | ✓（系统层直改 + 电源键直唤） |
| ChatGPT 透明悬浮语音球与 Google 双浮层热切 | 仅单默认助理生效 | ✓（毫秒级自动热切） | ✓（毫秒级热切 + 私有入口穿透） |
| 一键开启无障碍 & 掉线自动守护 | 需手动开启 | ✓（自动授 `WRITE_SECURE_SETTINGS`） | ✓（UID 0 强开与锁定） |

---

## 快速上手

1. 前往 [Releases](https://github.com/ken-0819/GVoice-Air/releases/latest) 下载最新 `GVoice-Air-x.x.x.apk` 安装（要求 Android 8.0 / API 26 及以上）。
2. **推荐配置（免 Root）**：启动 [Shizuku](https://github.com/RikkaApps/Shizuku)（无线调试），打开 GVoice Air → 切至底部「设置」→ 授权 Shizuku → 点击「Shizuku 设默认助理」与「一键开启无障碍」。
3. **Android 13 – 17 受限设置提示**：如系统禁止侧载应用开启无障碍，点击「解锁受限设置」进入应用信息页 → 点右上角 `⋮` → 允许受限制的设置，再返回开启无障碍即可。
4. **防杀保活建议**：在「设置 → 后台隐身与无障碍保活」中开启「后台隐藏卡片」「前台常驻保活服务」与「无障碍掉线自动守护」，并在电池设置中允许应用后台无限制运行。
5. **已 Root 设备**：可直接在首页开启「Root 模式（系统层直改）」，所有修改会自动备份原值，随时支持一键还原。

---

## 已适配 Android 版本与手机系统

- **Android 版本**：Android 8.0（API 26）~ Android 17（API 37），涵盖 Android 13+ 受限设置、Android 14+ `specialUse` 前台服务与 BAL 后台启动限制适配。
- **主流 ROM 家族**：vivo / iQOO（OriginOS / FuntouchOS）、小米 / Redmi / POCO（HyperOS / MIUI）、OPPO / 一加 / realme（ColorOS / OxygenOS / realme UI）、华为（HarmonyOS / EMUI）、荣耀（MagicOS）、三星（One UI）、魅族（Flyme）、努比亚 / 红魔 / 中兴（MyOS / REDMAGIC OS）、摩托罗拉 / 联想（Hello UI / ZUXOS）、华硕 / ROG（ZenUI / ROG UI）、Nothing OS、索尼 Xperia UI、传音 HiOS / XOS、Google Pixel 及类原生 AOSP。

---

## 从源码构建

本项目不依赖 Gradle 或重型 IDE，仅需标准 Android Build-Tools（`aapt2`、`d8`、`apksigner`）、`android-35` `android.jar`、JDK 11+ 与 Python 3 即可在 Linux / PRoot 环境下秒级编译：

```bash
git clone https://github.com/ken-0819/GVoice-Air.git
cd GVoice-Air
bash build.sh
```

- 首次本地构建若不存在 `scripts/gvoice-air.jks`，脚本会自动生成本地测试签名密钥（已通过 `.gitignore` 严格忽略，不会被提交至仓库）。
- 签名产物默认输出至 `dist/GVoice-Air-<version>.apk`，并自动校验 `resources.arsc` 未压缩且 4 字节对齐及 APK v2/v3 签名。

---

## 开源协议与致谢

本项目基于 [Apache License 2.0](LICENSE) 开源，完全免费使用。

项目集成了以下优秀开源组件（详见 [NOTICE](NOTICE)）：
- [RikkaApps / Shizuku-API](https://github.com/RikkaApps/Shizuku-API)（MIT License）
- [LSPosed / AndroidHiddenApiBypass](https://github.com/LSPosed/AndroidHiddenApiBypass)（Apache License 2.0）

> 声明：本工具仅用于合法的系统快捷唤起与辅助操作，请遵循各平台与 AI 服务的使用条款；软件按“原样”提供，作者不对因系统策略更新或第三方应用变动导致的功能差异承担责任。
