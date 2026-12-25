# 独立审计记录（2026-12-25）

对象：Gemini 分享《Android 云端编译指南》10 轮对话的最终方案
（GitHub Actions 云编译 AppLocale + Shizuku 改分应用语言）。
方式：不照抄其 9 个文件，按同一目标独立实现，逐条核对它的结论。
状态：**本地已建好，未推 GitHub，未在真机验证。**

## Gemini 说对的（采纳）

- 方向可行：Android 13+ 有系统级分应用语言，`cmd locale set-app-locales
  <包名> --user <id> --locales <语言>` 可由 shell 身份执行，清空语言
  （`--locales ""`）恢复跟随系统；设置存系统侧，重启保留，卸载工具不影响。
- 无 INTERNET 权限、原生 UI、只留 Shizuku API、参数数组直调
  `/system/bin/cmd` 不经 shell、正则校验包名/语言、5 秒超时、
  输出重定向 `/dev/null` 防管道死锁、防连点、主线程统一状态、
  全面屏 insets、仓库 Private、产物短保留——这些都成立，全部保留。
- 「不存在 100% 零风险」这句是对的；真正的特权入口是 Shizuku 本体。

## Gemini 说过头 / 没做满的（已修正）

1. **「最后审查通过，可以直接推送编译」不成立。** 代码与审计出自同一模型，
   没有真编译、没有真机记录。本次本地真编译就抓到一个它没提的点：
   AIDL 只要给一个方法标了事务号，其余方法也必须标（`setAppLocale = 1`），
   否则 aidl 编译器直接报错。
2. **Actions 没钉死。** 它提过把 `@v4` 换成完整 Commit SHA，最终版却仍是
   浮动标签。本版四个 Action 全部钉 SHA 并注版本：
   checkout v4.4.0、setup-java v4.9.1、setup-gradle v4.4.2、
   upload-artifact v4.6.2；另加 `persist-credentials: false`、
   关 Gradle 构建缓存、固定 `ubuntu-24.04`、编译后自动检查 APK
   权限（出现 INTERNET/QUERY_ALL_PACKAGES 等直接失败）并生成 SHA-256。
3. **`QUERY_ALL_PACKAGES` 没必要。** 它为读应用列表加了这个权限。
   本版改用清单 `<queries>` 声明 MAIN/LAUNCHER，只看有桌面图标的应用，
   权限面更小；列表外的手动填包名。代价：分身应用不在列表里，
   需手动填包名 + 分身用户ID（界面已注明）。
4. **「零权限」要打折。** Shizuku provider 的 AAR 会合并进它自己的
   `moe.shizuku.manager.permission.API_V23` 权限和 V3_SUPPORT 标记。
   本版在清单里显式声明，让它可见；APK 实测权限只有这一条。
5. **「不会封号 / 零残留」不能保证。** 走系统接口、不改游戏文件，风险低，
   但封号判定无人能打包票；残留也不是零：语言设置本身（目的所在）、
   无线调试配对记录都留在系统里。
6. **debug 签名的后果它没说清。** 云端每次构建签名不同，
   新 APK 不能覆盖安装旧的，必须先卸载。本版 README 已写明。
7. 小项：`buildConfig = true` 本应用用不上，已关；包名正则要求至少一个点；
   语言正则收紧为 BCP-47 子集并限长；用户ID 限 0–999999；
   预设按钮只填表不直接执行，防误触。

## 本地验证结果（2026-12-25 晚）

- 静态检查 `tests/check_project.py`：全部通过（含清单权限、
  Action 钉版、从 Kotlin 源码提取正则做接受/拒绝用例）。
- 真编译：本机沙箱代理会重置 Gradle 的 TLS 隧道，Gradle 依赖解析
  跑不通；改用同一套源码手动链路验证——aidl 生成、kotlinc 2.0.21
  编译（JDK 17、compileSdk 35、Shizuku API 13.1.5）、d8、aapt2、
  zipalign、apksigner 全部通过。Gradle 工程文件本身未经 Gradle 实跑，
  第一次云端/正常机器构建仍是它的首次验证。
- APK 实测：721 KB，包名 `com.local.applocale`，minSdk 33 / targetSdk 35，
  权限仅 `moe.shizuku.manager.permission.API_V23`，v3 签名验证通过，
  dex 内含 MainActivity / LocaleUserService / ShizukuProvider。
  SHA-256：`a2eeaf08d0dcb62939dbc9450eeb459b393d179e62999ef3f011bbfcb9a840c1`
  （本地 debug 签名版，`build/outputs/AppLocale-1.0.apk`）。

## 还没验证的（真机才算数）

- 具体设备上 Shizuku 无线调试启动 + 授权 + 改目标应用语言全流程。
- 两个 Sky 的实际包名；若是应用分身，分身的用户ID 是多少、
  `--user` 改过去是否生效。
- 系统设置等系统应用是否接受单独语言（可能被厂商策略挡下，
  失败时命令非零退出、原设置不变，界面会如实报码）。
- 目标应用对所选语言的实际映射（应用内语言资源是否齐全）。

## 残余风险（接受才用）

- Shizuku 本体是 shell 特权入口：只装官方版，改完关无线调试与开发者选项。
- 云端编译信任 GitHub 与 Maven/Google 仓库；钉版 + 关缓存 + 私有仓
  已把面压小，但不是零。
- 依赖未做 Gradle 校验和锁定（verification-metadata）：要再严一档，
  需在能跑 Gradle 的机器上生成后提交。
