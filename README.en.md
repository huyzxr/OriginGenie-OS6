<div align="center">

<img src="art/banner.png" alt="OriginGenie OS6 — Genie App Open/Close Animation for OriginOS 6 &amp; 7" width="100%">

# OriginGenie OS6

**OriginOS 7's fluid Genie app open &amp; close animation — cleanly ported to OriginOS 6**

[Tiếng Việt](README.md) · 🌐 **English** · [简体中文](README.zh.md) · [Русский](README.ru.md)

[![Release](https://img.shields.io/github/v/release/huyzxr/OriginGenie-OS6?style=for-the-badge&color=6A45FF&label=Release)](https://github.com/huyzxr/OriginGenie-OS6/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/huyzxr/OriginGenie-OS6/total?style=for-the-badge&color=2D6BFF&label=Downloads)](https://github.com/huyzxr/OriginGenie-OS6/releases)
[![License](https://img.shields.io/github/license/huyzxr/OriginGenie-OS6?style=for-the-badge&color=B43CF0&label=License)](LICENSE)
<br>
![OriginOS](https://img.shields.io/badge/OriginOS-6%20%26%207-34C759?style=flat-square&logo=android&logoColor=white)
![LSPosed](https://img.shields.io/badge/LSPosed-System%20Launcher-FF9500?style=flat-square)
![Languages](https://img.shields.io/badge/Languages-VI%20%C2%B7%20EN%20%C2%B7%20%E4%B8%AD%20%C2%B7%20RU-30B0C7?style=flat-square)

### [⬇️ Download Latest APK](https://github.com/huyzxr/OriginGenie-OS6/releases/latest) · [🌐 Interactive Website](https://huyzxr.github.io/OriginGenie-OS6/?lang=en)

</div>

---

**OriginGenie OS6** ports and enhances the **OriginGenie 1.8** LSPosed module (originally built for OriginOS 7) so it runs smoothly on **OriginOS 6** vivo / iQOO devices — adding a 1-tap Force Stop Launcher button, 4-language UI switching, and live GitHub Author/Release sync.

> 📱 Verified on **iQOO Z9 Turbo** (**OriginOS 6** · Android 16 / SDK 36 · `com.bbk.launcher2 16.0.0.811` · LSPosed).

## ✨ Features

| | |
| :--- | :--- |
| 🪄 **OriginOS 6 &amp; 7 Support** | 3-tier resolver (`Os6Contract`): keeps OriginOS 7 intact, verified fast path for OriginOS 6 (`16.0.0.811`, 51/51 symbols matched), and universal structural auto-discovery for other OS 6 launcher builds. |
| 🌊 **Fluid Genie Animation** | Cubic-Bézier window warp during app open &amp; close with mid-flight reversal support. |
| 🎛️ **4 Presets &amp; Fine Sliders** | Subtle / Standard / Snappy / Dramatic presets plus per-direction Speed, Bend, Stretch, Lift, and Corner tuning with live preview. |
| 🔄 **1-Tap Force Stop Launcher** | Built-in `com.bbk.launcher2` restart card with 2-tier fallback (Root `su` → identity-verified ordered broadcast `setShareIdentityEnabled(true)` to hooked launcher) and automatic return to Home. |
| 🌐 **4 Built-In Languages** | **Vietnamese · English · Chinese (Simplified &amp; Traditional) · Russian** — instant in-app switcher without changing system locale. |
| 👤 **Live Author &amp; GitHub Sync** | Real-time GitHub profile, avatar, repo stars, and latest release checker using `ETag` conditional requests, offline disk caching, and `NEW` update badge. |

## 🧩 OriginOS 6 Port Architecture (`Os6Contract`)

OriginOS 6 `com.bbk.launcher2` uses a different obfuscation layout from OriginOS 7. `Os6Contract.java` resolves launcher hooks in three safe tiers:

1. **Tier 1 — OriginOS 7 Upstream**: checks `u.m.m(Object):int`; when present, upstream OriginOS 7 resolution runs unchanged.
2. **Tier 2 — Verified OriginOS 6 Fast Path**: directly resolves verified `16.0.0.811` symbols (`n.n`, `n.k`, `n.j`, `n.p`, `n.l`, `n.a`, `n.d`, `f.j` / `f.a` / `f.k` / `e.c`).
3. **Tier 3 — Universal Structural Auto-Discovery**: anchors on unobfuscated classes (`apptransition.sfanim.Transition`, `WindowTransition`, `LauncherAppTransition`, `VivoFloatingIconView`) to dynamically locate hooks on other OriginOS 6 builds without crashing the launcher.

## 📥 Installation

1. Download **`OriginGenie-1.8-OS6.apk`** from [GitHub Releases](https://github.com/huyzxr/OriginGenie-OS6/releases/latest) and install it.
2. Open **LSPosed → Modules → OriginGenie**, enable the module, and check **System Launcher** (`com.bbk.launcher2`).
3. Open **OriginGenie**, pick your preferred preset, and tap **Force stop launcher** inside the app to apply right away.

## 🛠️ Build from Source

Requires JDK 17+, `apktool`, `aapt2`, Android SDK (`build-tools 36`, `platforms/android-36` &amp; `android-28`), and the original `OriginGenie-1.8.apk`:

```bash
git clone https://github.com/huyzxr/OriginGenie-OS6.git
cd OriginGenie-OS6
./build.sh /path/to/OriginGenie-1.8.apk
# Output: dist/OriginGenie-1.8-OS6.apk
```

## 👤 Authors & Credits

<table>
  <tr>
    <td><a href="https://github.com/huyzxr"><img src="https://github.com/huyzxr.png?size=160" width="76" alt="huyzxr"></a></td>
    <td><b><a href="https://github.com/huyzxr">@huyzxr</a></b> — <i>OriginOS 6 Port &amp; Enhancements</i><br>OriginGenie-OS6 · <a href="https://github.com/huyzxr/OriginManager">OriginManager</a> · <a href="https://github.com/huyzxr/vivo-iqoo-thermal-killer">vivo/iQOO Thermal Killer</a> · <a href="https://github.com/huyzxr/SmoothOrigin">SmoothOrigin</a></td>
  </tr>
  <tr>
    <td><a href="https://github.com/proshiv85-byte"><img src="https://github.com/proshiv85-byte.png?size=160" width="76" alt="proshiv85-byte"></a></td>
    <td><b><a href="https://github.com/proshiv85-byte">rDev (@proshiv85-byte)</a></b> — <i>Original Author (OriginOS 7)</i><br>Upstream repo: <a href="https://github.com/proshiv85-byte/OriginGenie">proshiv85-byte/OriginGenie</a></td>
  </tr>
</table>

If you find this project useful, please consider starring ⭐ both repositories!

## 📄 License

Port code, utilities, localizations, and website are licensed under [MIT](LICENSE). Full credit to the original creator **rDev ([@proshiv85-byte](https://github.com/proshiv85-byte))** for **[OriginGenie](https://github.com/proshiv85-byte/OriginGenie)** (OriginOS 7).
