# AppPrune

AppPrune 是一款 Android 应用清理工具，由 ShadyM_M 开发。可浏览和卸载应用，也可以通过运行监测与定位浮窗确认当前应用的包名。

当前正式版为 2.0.7，支持 Android 12 及以上。[下载正式 APK](https://github.com/Hatakuwatsuki/AppPrune/releases/tag/v2.0.7)

## 构建

需要 JDK 17 或以上、Gradle 9.6.1、Android SDK 37.1 和 Android Build Tools 37.0.0。在 `native-preview` 目录运行以下命令，生成未签名 APK 并运行单测。

```sh
gradle assembleRelease testDebugUnitTest
```

本地 APK 位于 `native-preview/build/outputs/apk/release`。

## Android CLI

CLI 默认可用。从已授权的 Android Shell 或 root 运行，目标为主空间（用户 0）。从电脑运行时在命令前加 `adb shell`。手机上的终端如果只有普通应用权限，应使用它已经获授权的 ADB Shell 或 root 会话。

```sh
content read --user 0 --uri content://local.appreclaim.cli/v1/help
content read --user 0 --uri content://local.appreclaim.cli/v1/status
content read --user 0 --uri content://local.appreclaim.cli/v1/list
content read --user 0 --uri content://local.appreclaim.cli/v1/info/com.example.app
content call --user 0 --uri content://local.appreclaim.cli --method v1.uninstall --arg com.example.app --extra confirm:s:com.example.app
```

读取命令输出 UTF-8 JSON。操作命令的 JSON 在 Android 输出的 `Result: Bundle[{json=…}]` 中。按响应的 `apiVersion`、`ok` 和 `code` 判断结果。应用清单受手机的「应用列表访问」权限约束。查询状态无需触发 Root 授权。

卸载使用 AppPrune 当前选择的模式，命令要明确指定包名并在 `confirm` 中确认同一包名。普通模式的 `confirm_in_app` 表示仍须在 AppPrune 确认。Shizuku 要已授权且服务在线，服务以 root 运行时与 Root 模式一样需要 root 调用。受保护应用会被拒绝。只有 `uninstalled` 表示 AppPrune 已复核卸载结果。若返回 `unknown` 或 `uninstall_unverified`，先用 `info` 查看实际状态。
