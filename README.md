# Aurora Android

Aurora（终端 AI 编程 Agent）的安卓应用版。**纯原生 UI，无 WebView**——手机上直接用 Aurora，背后是一个完整、可丢弃的本地 Ubuntu 环境。

```
┌──────────────────────────────────────────┐
│  Aurora Android (APK)                    │
│                                          │
│  Jetpack Compose 原生 UI                 │
│  （聊天流 / 工具卡片 / 设置 / 更新菜单）  │
│        │ HTTP + SSE (127.0.0.1:8718)     │
│        ▼                                 │
│  aurora serve  ←─ aurora 主仓新增的服务模式
│        │                                 │
│        ▼                                 │
│  proot ─ Ubuntu 22.04 rootfs（APK 内置） │
│                                          │
│  ✱ 全部文件在应用私有目录：卸载即删，   │
│    系统不留任何残余。                    │
└──────────────────────────────────────────┘
```

## 特性

- **本地原生 UI**：Jetpack Compose + Material 3，深色终端风主题，零 WebView
- **Ubuntu 后台环境**：APK 内置 proot + ubuntu-base 22.04 (arm64)，aurora 服务跑在 Ubuntu 里
- **卸载即删**：环境全部位于 `/data/data/com.aurora.mobile/`，Android 卸载时自动清除，不占系统空间
- **应用内更新**：右上菜单 → Check updates，直连 GitHub Releases 下载安装新版本
- **流式输出**：SSE 实时渲染 AI 回复、工具调用卡片、用量统计
- **会话持久化**：对话自动保存，重开应用自动恢复
- **前台服务保活**：通知栏常驻 + 看门狗自动重启（30s 内 3 次重试）
- **环境修复**：菜单 → Environment log → Repair env，一键重建 Ubuntu 环境

## 安装

从 [Releases](https://github.com/plxlaaa/aurora-android/releases) 下载 `aurora-android-vX.Y.Z.apk` 安装（需允许「安装未知应用」）。

首次启动：解压 Ubuntu 环境（约 20-40 秒）→ 自动启动后台服务 → 进入聊天。

## 配置

应用内 `Settings`：填 API Base URL / Model / API Key → Save → Test connection。

配置存储在 Ubuntu 环境内（`~/.config/aurora/`），随应用卸载一并删除。

## 架构说明

| 组件 | 来源 |
|---|---|
| Android 壳（Compose UI / 服务 / 更新） | 本仓库 |
| `aurora serve`（本地 HTTP API + SSE） | [aurora](https://github.com/plxlaaa/aurora) master 分支 `internal/serve` |
| proot（静态 arm64） | proot-me/proot-static-build |
| Ubuntu rootfs | ubuntu-base 22.04.5 arm64（Ubuntu 官方 cdimage） |

CI（`v*` tag 触发）自动完成：编译 aurora linux/arm64 → 下载 proot/rootfs → 打包进 APK → 签名 → 发 Release。

## 开发

```bash
# 资产放置（本地调试用）
cp proot-arm64 aurora-arm64 rootfs.tar.gz app/src/main/assets/

# 编译
gradle assembleRelease   # 产出 app/build/outputs/apk/release/app-release.apk
```

> targetSdk 刻意保持在 28：Android 10+ 禁止执行应用数据目录中的文件（W^X），
> proot rootfs 需要执行其内部二进制——与 Termux 同款取舍，侧载分发不受影响。

## 已知限制（v1.0.0）

- 未在真机全量实测的项目：proot 在具体机型内核上的兼容性、通知权限交互、应用内更新的系统安装器流程
- 单工作区（`/root/workspace`），文件导入导出、多会话切换待后续版本
- 停止按钮（中断回合）未实现（服务端 `POST /api/stop` 预留）
