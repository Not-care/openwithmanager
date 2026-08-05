# 贡献指南

感谢关注打开方式管理。

## 提交问题

请提供 Android 版本、设备型号、LSPosed 版本、作用域，以及应用内导出的错误日志。不要上传包含个人文件路径、URI 参数或其他敏感信息的原始 logcat。

## 提交代码

1. 从默认分支创建功能分支。
2. 保持用户界面中文，并为新增设置提供清晰的说明。
3. 不要提交 `.toolchain`、`local.properties`、`app/build`、APK 或设备日志。
4. 提交前运行 `./build.ps1` 或 `:app:lintDebug :app:assembleDebug`。
5. 在 Pull Request 中说明行为变化和测试方式。
