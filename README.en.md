<div align="center">

<img src="art/banner.png" alt="OriginGenie OS6 — Genie App Open/Close Animation for OriginOS 6 &amp; 7" width="100%">

# OriginGenie OS6

**OriginOS 7's fluid Genie app open &amp; close animation — cleanly ported to OriginOS 5 &amp; 6**

[Tiếng Việt](README.md) · 🌐 **English** · [简体中文](README.zh.md) · [Русский](README.ru.md)

[![Release](https://img.shields.io/github/v/release/huyzxr/OriginGenie-OS6?style=for-the-badge&color=6A45FF&label=Release)](https://github.com/huyzxr/OriginGenie-OS6/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/huyzxr/OriginGenie-OS6/total?style=for-the-badge&color=2D6BFF&label=Downloads)](https://github.com/huyzxr/OriginGenie-OS6/releases)
[![License](https://img.shields.io/github/license/huyzxr/OriginGenie-OS6?style=for-the-badge&color=B43CF0&label=License)](LICENSE)
<br>
![OriginOS](https://img.shields.io/badge/OriginOS-5%20%C2%B7%206%20%C2%B7%207-34C759?style=flat-square&logo=android&logoColor=white)
![LSPosed](https://img.shields.io/badge/LSPosed-System%20Launcher-FF9500?style=flat-square)
![Languages](https://img.shields.io/badge/Languages-VI%20%C2%B7%20EN%20%C2%B7%20%E4%B8%AD%20%C2%B7%20RU-30B0C7?style=flat-square)

### [⬇️ Download Latest APK](https://github.com/huyzxr/OriginGenie-OS6/releases/latest) · [🌐 Interactive Website](https://huyzxr.github.io/OriginGenie-OS6/?lang=en)

</div>

---

**OriginGenie OS6** ports and enhances the **OriginGenie 1.8** LSPosed module (originally built for OriginOS 7 by `@proshiv85-byte`) so **one single APK** runs smoothly across **OriginOS 5, OriginOS 6, and OriginOS 7** vivo / iQOO devices — adding a 1-tap Force Stop Launcher button, 4-language UI switching, and live GitHub Authors/Releases sync.

> 📱 Verified on both **OriginOS 6** (`com.bbk.launcher2 16.0.0.811` · Android 16 · iQOO Z9 Turbo) and **OriginOS 5** (`com.bbk.launcher2 15.0.1.690` · Android 15) · LSPosed.

## ✨ Features

| | |
| :--- | :--- |
| 🪄 **OriginOS 5, 6 &amp; 7 Support** | Universal resolver: preserves OriginOS 7 upstream, supports OriginOS 6 (`Os6Contract`, verified on `16.0.0.811` + auto-discovery), and supports OriginOS 5 (`Os5Contract`, verified on `15.0.1.690` + auto-discovery). |
| 🌊 **Fluid Genie Animation** | Cubic-Bézier window warp during app open &amp; close with mid-flight reversal support. |
| 🚀 **Smooth Engine v1.8.2 (Zero Visual Loss)** | Scanline-adaptive factorized AGSL shader (4–8× lighter GPU on full-screen frames, full 8-tap AA in the Genie neck), non-blocking `SyncFence` handoff, 45s warm `HardwareBuffer` pool, 60/90/120/144Hz/LTPO dynamic lookahead, and leak-free `Bitmap`/`Transaction` cleanup. |
| 🎛️ **4 Presets &amp; Fine Sliders** | Subtle / Standard / Snappy / Dramatic presets plus per-direction Speed, Bend, Stretch, Lift, and Corner tuning with live preview. |
| 🔄 **1-Tap Force Stop Launcher** | Built-in `com.bbk.launcher2` restart card with 2-tier fallback (Root `su` → identity-verified ordered broadcast `setShareIdentityEnabled(true)` to hooked launcher) and automatic return to Home. |
| 🌐 **4 Built-In Languages** | **Vietnamese · English · Chinese (Simplified &amp; Traditional) · Russian** — instant in-app switcher without changing system locale. |
| 👤 **Live GitHub Sync &amp; In-App Updater** | Real-time GitHub avatars, stats, and latest release checker (`ETag` + offline cache), `NEW` badge, **one-tap in-app APK download &amp; install**, plus **GitHub Actions** auto-release on `v*` tags. |

## 🧩 Multi-Gen Port Architecture (`Os6Contract` + `Os5Contract`)

Each OriginOS generation uses a different `com.bbk.launcher2` transition structure and obfuscation map. The module safely detects and adapts across all three:

1. **OriginOS 7 Upstream**: checks `u.m.m(Object):int`; when present, upstream resolution runs unchanged.
2. **OriginOS 6 (`Os6Contract.java`)**: verified 51/51 symbol fast path on `16.0.0.811` (`n.n`, `n.k`, `n.j`, `n.p`, `n.l`, `n.a`, `n.d`, `f.j`) + structural auto-discovery from `apptransition.sfanim.*`.
3. **OriginOS 5 (`Os5Contract.java`)**: dedicated adapter for `com.bbk.launcher2.quickstepAppTransition.remote.*` (verified on `15.0.1.690`: `remote.b`, `j$c`, `LauncherAppTransition`, `mSpringParams[24]`, `IconController`) + structural auto-discovery for other OS 5 builds.

## 📥 Installation

1. Download **`OriginGenie-1.8.3-OS5-6-7.apk`** from [GitHub Releases](https://github.com/huyzxr/OriginGenie-OS6/releases/latest) and install it.
2. Open **LSPosed → Modules → OriginGenie**, enable the module, and check **System Launcher** (`com.bbk.launcher2`).
3. Open **OriginGenie**, pick your preferred preset, and tap **Force stop launcher** inside the app to apply right away.

## 🛠️ Build from Source

Requires JDK 17+, `apktool`, `aapt2`, Android SDK (`build-tools 36`, `platforms/android-36` &amp; `android-28`), and the original `OriginGenie-1.8.apk`:

```bash
git clone https://github.com/huyzxr/OriginGenie-OS6.git
cd OriginGenie-OS6
./build.sh /path/to/OriginGenie-1.8.apk
# Output: dist/OriginGenie-1.8.3-OS5-6-7.apk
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
