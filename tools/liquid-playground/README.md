# Simple UI · Liquid Gallery 入口

从 `Simple_Chat_R` 运行 `./tools/liquid-playground/run-gallery.ps1`，会构建同级目录 `Simple_UI/oc-ui-liquid` 的画廊并更新 `artifacts/liquid-gallery.exe`。实验窗和 Gallery 都直接使用同一份 Rust 源码、WGSL 和 Lucide 图标，不在聊天项目另存副本。首次运行由 Simple UI 脚本准备固定版本的 Plico。

也可直接运行 `cargo run --manifest-path tools/liquid-playground/Cargo.toml --locked --bin liquid-gallery`。原单控件对照窗的目标名为 `liquid-button-lab`。组件源码和验证方式见 `../Simple_UI/oc-ui-liquid/README.md`（相对聊天仓库根目录）。
