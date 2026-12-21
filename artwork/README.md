# Simple 图标源

- `simple-cat.svg`：原项目 `app/src/main/java/com/simplechat/app/ui/common/Icon.kt` 中从同名 SVG 引入的 `SimpleCatOutlinePath` 与 `SimpleCatOpenEyesPath`，沿用原始 24×24 viewBox、2 单位描边、圆端和圆角。空态与启动器共用一份矢量资源。
- `lucide/`：来自 Simple UI 的 `gpui-kit-assets 0.12.0` 所附 Lucide 1.43.0 SVG；许可证保留在 `LICENSE-LUCIDE`，同时随 APK 打包。
- 在仓库根目录运行 `python scripts/import_icons.py` 更新 Android 资源，`python scripts/import_icons.py --check` 核对同步。页面通过 `painterResource` 加载，颜色由语义令牌提供。不要在 UI 代码中重新描图或用字体符号替代。
