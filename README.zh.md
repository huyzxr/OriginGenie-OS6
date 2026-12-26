<div align="center">

<img src="art/banner.png" alt="OriginGenie OS6 — 适用于 OriginOS 6 与 7 的神奇效果应用动画" width="100%">

# OriginGenie OS6

**OriginOS 7 丝滑神奇效果（Genie）应用打开/关闭动画 — 完整移植适配 OriginOS 6**

[Tiếng Việt](README.md) · [English](README.en.md) · 🌐 **简体中文** · [Русский](README.ru.md)

[![版本](https://img.shields.io/github/v/release/huyzxr/OriginGenie-OS6?style=for-the-badge&color=6A45FF&label=%E7%89%88%E6%9C%AC)](https://github.com/huyzxr/OriginGenie-OS6/releases/latest)
[![下载量](https://img.shields.io/github/downloads/huyzxr/OriginGenie-OS6/total?style=for-the-badge&color=2D6BFF&label=%E4%B8%8B%E8%BD%BD%E9%87%8F)](https://github.com/huyzxr/OriginGenie-OS6/releases)
[![协议](https://img.shields.io/github/license/huyzxr/OriginGenie-OS6?style=for-the-badge&color=B43CF0&label=%E5%8D%8F%E8%AE%AE)](LICENSE)
<br>
![OriginOS](https://img.shields.io/badge/OriginOS-6%20%26%207-34C759?style=flat-square&logo=android&logoColor=white)
![LSPosed](https://img.shields.io/badge/LSPosed-%E7%B3%BB%E7%BB%9F%E6%A1%8C%E9%9D%A2-FF9500?style=flat-square)
![多语言](https://img.shields.io/badge/%E8%AF%AD%E8%A8%80-VI%20%C2%B7%20EN%20%C2%B7%20%E4%B8%AD%20%C2%B7%20RU-30B0C7?style=flat-square)

### [⬇️ 下载最新 APK](https://github.com/huyzxr/OriginGenie-OS6/releases/latest) · [🌐 项目主页与在线演示](https://huyzxr.github.io/OriginGenie-OS6/?lang=zh)

</div>

---

**OriginGenie OS6** 将原本仅支持 OriginOS 7 的 LSPosed 模块 **OriginGenie 1.8** 完整移植至 **OriginOS 6**（vivo / iQOO），并新增一键强行停止桌面、4 语言即时切换以及作者与 GitHub 实时同步卡片。

> 📱 已在 **iQOO Z9 Turbo**（**OriginOS 6** · Android 16 / SDK 36 · `com.bbk.launcher2 16.0.0.811` · LSPosed）实机验证通过。

## ✨ 核心功能

| | |
| :--- | :--- |
| 🪄 **同时兼容 OriginOS 6 与 7** | 三层解析机制（`Os6Contract`）：保留 OriginOS 7 原生路径、OriginOS 6（`16.0.0.811`）51/51 符号快速匹配，以及面向其他 OS 6 版本的通用结构自动探测。 |
| 🌊 **丝滑神奇效果曲线** | 打开与关闭应用时窗口沿三次贝塞尔曲线平滑变形，完整支持动画中途打断与反向回弹。 |
| 🎛️ **4 套预设与详细微调** | 轻柔 / 标准 / 轻快 / 夸张一键切换，支持分别调节打开与关闭的速度、弯曲度、拉伸度、上滑回弹高度与圆角，并带实时预览。 |
| 🔄 **一键强行停止桌面** | 内置重启 `com.bbk.launcher2` 按钮，双层回退（Root `su` → 带发送方身份校验 `setShareIdentityEnabled(true)` 的有序广播通知桌面重启）并自动返回主屏幕。 |
| 🌐 **内置 4 种语言** | **越南语 · 英语 · 简体/繁体中文 · 俄语** — 应用内一键切换，无需更改系统语言。 |
| 👤 **作者与 GitHub 实时同步** | 通过 GitHub REST API（支持 `ETag` 与离线缓存）实时同步作者头像、简介、仓库星标和最新版本，有新版时自动显示 `新版` 徽章。 |

## 📥 安装步骤

1. 在 [GitHub Releases](https://github.com/huyzxr/OriginGenie-OS6/releases/latest) 下载 **`OriginGenie-1.8-OS6.apk`** 并安装。
2. 打开 **LSPosed → 模块 → OriginGenie**，启用模块并勾选 **系统桌面**（`com.bbk.launcher2`）。
3. 打开 **OriginGenie**，选好预设后点击应用内的 **强行停止桌面** 即可立即生效。

## 🛠️ 从源码构建

```bash
git clone https://github.com/huyzxr/OriginGenie-OS6.git
cd OriginGenie-OS6
./build.sh /path/to/OriginGenie-1.8.apk
# 输出：dist/OriginGenie-1.8-OS6.apk
```

## 👤 作者与致谢

<table>
  <tr>
    <td><a href="https://github.com/huyzxr"><img src="https://github.com/huyzxr.png?size=160" width="76" alt="huyzxr"></a></td>
    <td><b><a href="https://github.com/huyzxr">@huyzxr</a></b> — <i>OriginOS 6 移植与扩展功能</i><br>OriginGenie-OS6 · <a href="https://github.com/huyzxr/OriginManager">OriginManager</a> · <a href="https://github.com/huyzxr/vivo-iqoo-thermal-killer">vivo/iQOO Thermal Killer</a> · <a href="https://github.com/huyzxr/SmoothOrigin">SmoothOrigin</a></td>
  </tr>
  <tr>
    <td><a href="https://github.com/proshiv85-byte"><img src="https://github.com/proshiv85-byte.png?size=160" width="76" alt="proshiv85-byte"></a></td>
    <td><b><a href="https://github.com/proshiv85-byte">rDev (@proshiv85-byte)</a></b> — <i>原作者（OriginOS 7）</i><br>原版仓库：<a href="https://github.com/proshiv85-byte/OriginGenie">proshiv85-byte/OriginGenie</a></td>
  </tr>
</table>

如果对你有帮助，欢迎为两个仓库点上 ⭐ 支持！

## 📄 开源协议

移植代码、扩展功能、本地化翻译及网页遵循 [MIT](LICENSE) 协议。特别致谢原作者 **rDev（[@proshiv85-byte](https://github.com/proshiv85-byte)）** 开发的 OriginOS 7 原版 **[OriginGenie](https://github.com/proshiv85-byte/OriginGenie)**。
