# SIM Auto Unlock

[![release](https://github.com/MikotoNetwork/SIMUnlockMoudle/actions/workflows/build-apk.yml/badge.svg)](https://github.com/MikotoNetwork/SIMUnlockMoudle/actions/workflows/build-apk.yml)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](https://opensource.org/licenses/Apache-2.0)
[![Platform](https://img.shields.io/badge/Platform-Android-green.svg)](https://developer.android.com)

基于 [![API](https://img.shields.io/badge/API-102-brightgreen)](https://github.com/libxposed/api) 的 LSPosed 模块，实现类似澎湃 OS 的重启后 SIM 卡 PIN 自动解锁。

## 功能特性

- **开机自动解锁**：注入 `com.android.systemui`，监听系统标准 `SIM_STATE_CHANGED` 广播，并结合开机兜底检查与 `USER_UNLOCKED` 补查触发解锁，不依赖特定 ROM 的私有锁屏实现（已验证适配 ColorOS 等定制系统）。
- **单卡 / 双卡独立管理**：主界面自动检测设备卡槽数量，支持为 SIM 1、SIM 2 分别设置 PIN 码；留空卡槽不执行自动解锁。
- **单次尝试防锁卡**：仅在成功拿到明文 PIN 并真正调用 `supplyIccLockPin` 时记录该卡槽已尝试，每次开机每个卡槽最多向基带提交一次 PIN，防止误填或异常重试触发 PUK 锁定。
- **Android Keystore / TEE 加密**：PIN 使用不可导出的 AES-256-GCM 密钥加密，优先使用 StrongBox，不可用时回退 TEE / Android Keystore；不再依赖可被 Root 伪造的 `Build.*` 设备特征派生密钥。
- **AIDL Binder 跨进程加密**：模块界面通过定向握手广播获取 SystemUI 注入进程中的 `IPinCryptoService` Binder，PIN 明文仅通过 AIDL 同步调用传输，不再进入系统广播队列。
- **双层调用校验**：AIDL 服务端校验调用方必须为模块应用 UID，并校验 `RemotePreferences` 中的随机 `control_token`。
- **零敏感日志**：运行日志仅输出 Hook 状态、卡槽编号及系统返回的状态码，不输出任何 PIN 明文或密文。

## 环境要求

| 项目 | 要求 |
| :--- | :--- |
| **Xposed 框架** | 支持 Modern Xposed API 102 的 LSPosed |
| **模块作用域** | 系统界面（`com.android.systemui`） |
| **构建 JDK** | Java 17 |
| **字体裁剪（本地/CI）** | Python 3 + `fonttools` + `brotli` |

## 使用方法

1. 从本仓库 [Releases](https://github.com/MikotoNetwork/SIMUnlockMoudle/releases/latest) 下载并安装模块 APK。
2. 打开 **LSPosed 管理器 → 模块**，启用本模块并勾选作用域 **系统界面（`com.android.systemui`）**。
3. 重启手机（覆盖升级后同样建议重启，以刷新 SystemUI 注入状态）。
4. 打开模块主界面，输入需要自动解锁的卡槽 PIN 码（无需解锁的卡槽留空），点击 **加密保存配置**。
5. 再次重启设备，开机后模块将自动完成 SIM 卡 PIN 解锁。

> 保存 PIN 时模块界面会向 SystemUI 请求加密，成功后由模块应用写入 `RemotePreferences`。若提示超时，请确认模块已激活且作用域已勾选系统界面，然后重启重试。

### 日志排查

打开 **LSPosed 管理器 → 日志**，搜索关键词 `SimAutoUnlock`：

- `Hooked SystemUI Application.onCreate`：模块已成功注入 SystemUI。
- `SIM slot 0 unlock attempted, resultType=0`：卡槽 1 解锁成功（`0` 对应 `PIN_RESULT_TYPE_SUCCESS`；其他数值表示 PIN 错误或解锁异常）。
- `SIM slot 1 skipped (no PIN configured)`：该卡槽未配置 PIN，已跳过。
- `decrypt failed` / `encrypt pin failed`：Keystore 加解密异常，可尝试重新保存 PIN 或重启后重试。

## 开发与构建

### 核心目录结构

```text
app/src/main/
├── aidl/cn/ltingyuanfang/simunlockmoudle/core/
│   └── IPinCryptoService.aidl        # SystemUI 侧加密服务接口
├── java/cn/ltingyuanfang/simunlockmoudle/
│   ├── MainActivity.java             # 配置界面，AIDL 请求加密并写 RemotePreferences
│   └── core/
│       ├── SimUnlockModule.java      # libxposed API 102 入口、解锁逻辑、AIDL Stub
│       └── PinCrypto.java            # Android Keystore / TEE AES-256-GCM 加解密
└── resources/META-INF/xposed/
    ├── java_init.list                # 注册 cn.ltingyuanfang.simunlockmoudle.core.SimUnlockModule
    ├── scope.list                    # 声明 com.android.systemui
    └── module.prop                   # minApiVersion=102 / targetApiVersion=102
    字体裁剪相关：

```text
font-source/                         # 完整原始字体（提交进仓库，如 noto_sans_sc.ttf）
app/build/generated/font-res/font/   # 构建时由 subsetFonts 任务生成的子集字体
```

### 依赖与 AIDL 配置

在 settings.gradle(.kts) 中确保已包含 mavenCentral()，并在 app/build.gradle(.kts) 中启用 AIDL 并引入依赖：

```kotlin
android {
    buildFeatures {
        viewBinding = true
        aidl = true
    }
}

dependencies {
    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("io.github.libxposed:service:102.0.0")
    implementation("com.google.android.material:material:1.9.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
}
```

### 混淆配置（R8 / ProGuard）

```proguard
-dontwarn io.github.libxposed.**
-keep class cn.ltingyuanfang.simunlockmoudle.** { *; }
-keep class io.github.libxposed.** { *; }
```

## 字体自动子集化

app/build.gradle.kts 中内置 subsetFonts 任务，在 preBuild 前自动执行：

1. 扫描项目源码/资源中的字符；
2. 合并 ASCII 可见字符、常用中文标点及 GB2312 一级常用字兜底；
3. 调用 python3 -m fontTools.subset 裁剪 font-source/ 中的完整字体；
4. 输出到 build/generated/font-res/font/ 并注入 sourceSets.main.res，代码中的 R.font.noto_sans_sc 引用保持不变。

本地构建前需安装：

```bash
sudo apt install -y python3 python3-fonttools python3-brotli
```

未安装 Python/fontTools 时会自动回退为直接复制原始字体，不会导致构建失败，但 APK 体积不会被裁剪。

GitHub Actions 自动构建

工作流文件位于 .github/workflows/build-apk.yml：

· 自动安装 Python 与 fonttools、brotli，配合 Gradle 的 subsetFonts 任务完成构建期字体裁剪；
· Release 签名构建：在仓库 Settings → Secrets 中配置 KEYSTORE_BASE64、KEYSTORE_PASSWORD、KEY_ALIAS、KEY_PASSWORD；推送 v* 标签时自动创建 GitHub Release；
· Debug 构建：未配置签名 Secrets 时自动回退构建 Debug APK 并上传产物。

## 注意事项

· 升级后需重新保存 PIN：新版本 Keystore 密钥归属于 SystemUI UID；旧版本由模块应用 UID 生成的 v2: 密文无法跨 UID 解密。旧版 Build.* 派生密文仍可兼容读取，但建议升级后重新输入保存一次，使全部配置统一进入 TEE 保护。
· 修改 SIM 卡 PIN 码后，请及时在模块主界面更新并重新保存。
· Keystore 密钥绑定设备及 SystemUI UID；恢复出厂、清除系统数据、切换 ROM 或迁移至其他设备后，原密文无法解密，需要重新保存 PIN。
· 覆盖安装或更新模块后建议重启手机，确保 LSPosed 重新注入 SystemUI。
· 威胁模型说明：本方案可防止配置被拷贝后离线爆破、伪造 Build.* 设备特征还原密钥以及跨设备迁移解密；但无法防御已获取 Root 权限并在运行时 Hook 进程、读取内存或拦截 Binder 事务的本地攻击者。PIN 最终仍需以明文形式提交给基带。

## 免责声明与使用限制

· 免责声明：本模块按“现状”（AS IS）提供，仅供个人学习、研究与个人设备自用。使用本模块可能涉及系统修改、SIM 卡锁定（如因误填或更改 PIN 导致触发 PUK 锁）及其他不可预见的风险，由此产生的一切直接或间接后果均由使用者自行承担，作者不承担任何责任。
· 原版支持边界：作者仅认可本仓库 Releases 发布的原版安装包；对于第三方搬运、重新打包或自行修改代码构建的版本所引发的任何问题，作者不提供技术支持且不承担任何责任。
· 禁止商用与贩卖：本项目完全免费开源，严禁任何个人或组织将本项目代码、编译产物（APK）或其修改版本用于商业用途、收费分发、捆绑销售或倒卖牟利。

开源协议

本项目基于 [![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](https://opensource.org/licenses/Apache-2.0)
 开源，归属声明见 [NOTICE](https://github.com/MikotoNetwork/SIMUnlockMoudle/blob/main/NOTICE)。