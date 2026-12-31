# S-Guard

安卓后台守护工具：通过已配对的无线 ADB 通道，在手机本地完成 Shizuku 恢复、无障碍服务恢复、普通应用保活和常驻通知隐藏。不需要 root，不需要电脑常开。

当前版本：0.8.0（versionCode 26），包名 `local.sguard.recovery`，最低 Android 11（API 30），目标 Android 15（API 35）。

## 功能

- **无线 ADB 自动重连**：通过 mDNS 发现手机无线调试端口并自动连接，端口变化、旧记录残留时自动退避重试。
- **Shizuku 恢复**：Shizuku 掉线或开机后，经 ADB 通道自动拉起 `shizuku_server` 并回读验证。
- **无障碍守护**：选中的应用无障碍授权被关闭或进程被杀后，自动恢复授权并重新绑定。
- **普通应用保活**：给名单内应用提升进程回收优先级、豁免后台限制（Doze 白名单、待机桶、闲置豁免）；进程消失时经显式广播后台拉起，不打开应用界面。
- **常驻通知隐藏**：隐藏划不掉的系统/应用常驻通知（如 USB 调试、开发模式提醒），规则持久化，同类通知再次出现自动隐藏；取消隐藏可恢复仍有效的原通知。
- **清理后台**：一键清理普通后台进程，自动跳过保护名单、S-Guard 和 Shizuku。
- **自身保活**：前台服务、划掉任务卡自重启、shell 看门狗互拉、开机自启与失败重试。

## 原理

1. 首次激活时，用电脑 ADB 把 shell 桥（`sguard-bridge.jar`）和看门狗脚本部署到手机，并授予应用 `WRITE_SECURE_SETTINGS`、`DUMP` 等权限，同时生成随机令牌。
2. 应用与 shell 桥之间通过仅监听 `127.0.0.1:47744` 的本地通道通信，双方随机挑战 + HMAC-SHA256 认证；未认证请求不提供任何数据或操作。
3. 日常守护在手机本地闭环：应用前台服务 + shell 看门狗互相检查、互相拉起；无线 ADB 通道只用于恢复 shell 桥和 Shizuku。
4. 保活通过 shell 权限调用系统接口（`setProcessImportant`、后台豁免、Provider 引用、显式广播拉起等），不修改目标应用本身。

## 安装

### 方式一：手动构建（推荐先看构建说明）

需要 JDK 17+、Android SDK（platform android-35、build-tools 35.0.0）。

```powershell
# Windows PowerShell，在仓库根目录
.\BUILD_LOCAL.ps1 -OutputApk .\SGuard-v0.8.0.apk -SigningDir .\signing
```

- 首次构建会在 `-SigningDir` 目录生成你自己的签名密钥（`sguard.p12`）和随机密码配置（`signing.json`）。**这两个文件不要提交到任何仓库**，`.gitignore` 已默认排除。
- 也可以用 Android Studio 打开本仓库用 Gradle 构建（AGP 9.2.0，Gradle 9.4.1）；`app/build.gradle` 的版本与手动构建保持一致。注意 Gradle 构建不会自动重编 shell 桥，改了 `tools/` 下代码时先跑一次 `BUILD_LOCAL.ps1` 更新 `app/src/main/assets/sguard-bridge.jar`。

### 方式二：安装 APK 后激活

1. 安装 APK，打开应用。
2. 手机开启开发者选项 → 无线调试，并与电脑连同一 WiFi；在电脑上完成无线 ADB 配对（`adb pair`）。
3. 在电脑上运行激活脚本，把 shell 桥部署到手机并授权：

```powershell
.\ACTIVATE_ADB.ps1 -AdbPath <adb.exe 路径> -Serial <adb devices 中的序列号>
```

4. 回到应用：开启「保活与无障碍守护」和「Shizuku 掉线与开机恢复」，按需添加保护应用；在系统设置里给 S-Guard 允许自启动、后台耗电，并按需要锁定最近任务。通知隐藏需要在系统设置中授予「通知使用权」。

## 权限说明

| 权限 | 用途 |
| --- | --- |
| `INTERNET` | 连接手机本地无线 ADB 通道与 127.0.0.1 本地通道；不访问外网服务器 |
| `WRITE_SECURE_SETTINGS` | 恢复无障碍授权、写入守护配置快照（激活时经 ADB 授予） |
| `DUMP` | 读取系统状态做守护检查（激活时经 ADB 授予） |
| `RECEIVE_BOOT_COMPLETED` | 开机后恢复守护 |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_SPECIAL_USE` | 前台守护服务 |
| `POST_NOTIFICATIONS` | 守护状态通知 |
| 通知使用权（系统设置授予） | 读取并隐藏常驻通知 |

应用不申请相册、通讯录、定位等权限，不上传任何数据；所有配置和日志只保存在手机本地。

## 已知边界

- 完全重启后，shell 桥首次启动需要无线调试开启且与已配对设备同网，或用电脑再次激活；无 root 无法保证在无线调试不可用时自恢复。
- 解锁前只有 Direct Boot 部分运行，保活拉起在解锁后完成。
- 没有导出开机接收器/Provider 且严格校验广播来源的应用，可能无法后台拉起，需要手动打开一次。
- 强行停止 S-Guard 本身会中断保护，直到下次手动打开或重启恢复。
- 保活会增加内存占用和耗电；系统极低内存或厂商强制清理仍可能结束进程，随后由守护检查恢复。
- 厂商的自启动/后台耗电/最近任务锁定设置属于系统配置，新加入的应用需在系统设置中逐项允许。

## 安全说明

- 本工具使用 ADB shell 权限工作，能力接近电脑连接手机调试时的权限范围。只在你自己的设备上使用，只保护你信任的应用。
- 本地通道只监听回环地址并做双向 HMAC 认证；令牌只保存在手机 shell 私有文件和应用私有配置中。
- 仓库不包含任何签名密钥、令牌或个人数据；构建时生成的签名文件请自行保管，不要提交。
- 隐藏通知只影响通知的显示与暂存，不删除应用数据；取消隐藏可恢复原通知。

## 许可证

MIT，见 [LICENSE](LICENSE)。

> 仓库说明：本仓库只包含文本源码。二进制文件 `app/src/main/assets/sguard-bridge.jar` 与各密度 `mipmap-*/ic_launcher*.png` 未入库：bridge jar 由 `BUILD_LOCAL.ps1` 从 `tools/` 源码重新编译生成；图标为自适应矢量图标（`mipmap-anydpi-v26/` + `drawable/ic_launcher_*.xml`），minSdk 30 无需 PNG 兜底。
