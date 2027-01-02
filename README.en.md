<div align="center">

<img src="art/banner.png" alt="OriginGenie OS6 — Genie App Open/Close Animation for OriginOS 6 &amp; 7" width="100%">

# OriginGenie OS6

**Fluid Genie app open &amp; close animation — automatic Dual-ROM support for China (OriginOS 5/6/7 · `com.bbk.launcher2`) &amp; Global (OriginOS 6 Global · `com.android.launcher3`)**

[Tiếng Việt](README.md) · 🌐 **English** · [简体中文](README.zh.md) · [Русский](README.ru.md)

[![Release](https://img.shields.io/github/v/release/huyzxr/OriginGenie-OS6?style=for-the-badge&color=6A45FF&label=Release)](https://github.com/huyzxr/OriginGenie-OS6/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/huyzxr/OriginGenie-OS6/total?style=for-the-badge&color=2D6BFF&label=Downloads)](https://github.com/huyzxr/OriginGenie-OS6/releases)
[![License](https://img.shields.io/github/license/huyzxr/OriginGenie-OS6?style=for-the-badge&color=B43CF0&label=License)](LICENSE)
<br>
![ROM](https://img.shields.io/badge/ROM-CN%20OriginOS%205%C2%B76%C2%B77%20%7C%20Global%20OS%206-34C759?style=flat-square&logo=android&logoColor=white)
![LSPosed](https://img.shields.io/badge/LSPosed-System%20Launcher-FF9500?style=flat-square)
![Languages](https://img.shields.io/badge/Languages-VI%20%C2%B7%20EN%20%C2%B7%20%E4%B8%AD%20%C2%B7%20RU-30B0C7?style=flat-square)

### [⬇️ Download Latest APK](https://github.com/huyzxr/OriginGenie-OS6/releases/latest) · [🌐 Interactive Website](https://huyzxr.github.io/OriginGenie-OS6/?lang=en)

</div>

---

**OriginGenie OS6** ports and enhances the **OriginGenie 1.8** LSPosed module (originally built for OriginOS 7 by `@proshiv85-byte`) so **one single APK** automatically hooks both **China ROMs (OriginOS 5, 6, 7 — `com.bbk.launcher2`)** and **Global ROMs (OriginOS 6 Global — `com.android.launcher3`)** on vivo / iQOO devices — adding a 1-tap Force Stop Launcher button, 4-language UI switching, SmoothOrigin download, and live GitHub in-app updates.

> 📱 Bytecode-verified on all three platforms: **China OriginOS 6** (`com.bbk.launcher2 16.0.0.811` · Android 16), **Global OriginOS 6** (`com.android.launcher3 16.0.0.830` · Android 16 · `overseas=1`), and **OriginOS 5** (`com.bbk.launcher2 15.0.1.690` · Android 15) · LSPosed.

## ✨ Features

| | |
| :--- | :--- |
| 🌏 **China &amp; Global ROM Auto-Hook** | Single APK supports both launcher packages (`com.bbk.launcher2` for China OriginOS 5/6/7 and `com.android.launcher3` for Global OriginOS 6 `16.0.0.830`): auto-matches `gdt.gdm`/`gdh.gdj` fast path + custom `gda..gdz` R8 dictionary discovery, dual LSPosed scope, `HomeStore`, and Force Stop Launcher. |
| 🌊 **Fluid Genie Animation** | Cubic-Bézier window warp during app open &amp; close with mid-flight reversal support. |
| 🧬 **Two modes: Unoptimized &amp; Optimized** | **Unoptimized** is the untouched original OriginGenie 1.8 animation, verified automatically against 1.8 in every release (`test/verify_engine_unchanged.py`). **Optimized** (default) runs on its own copy (`Smooth*`) with a **dedicated EGL/GLES 3.0 renderer (`GenieGl`)** completely off the launcher's `RenderThread` (native 1.0× sharpness, self-tested with automatic HWUI fallback), dedicated **60 Hz** pacing (`preferredFrameTimeline`, ADPF `≤ 10 ms`, 33 ms cold-start recapture) + **144 Hz** full-rate throughput, and smooth sideways swipe tracking (`SidewaysShift`). Switch live in the app without restarting the launcher. |
| ✨ **SplashScreen Tip &amp; Live 2-Way Synced Toggle** | Built-in visual tip recommending disabling **SplashScreen** for cleaner Genie app-opening animations, plus an in-app switch synced live 2-way with Developer Options (`Settings.System["splash_screen_use_legacy_v2"]`, supporting both zero-root hooked launcher broadcast and Root `su` fallback) and a 1-tap Developer Options shortcut. |
| 🎛️ **4 Presets &amp; Fine Sliders** | Subtle / Standard / Snappy / Dramatic presets plus per-direction Speed, Bend, Stretch, Lift, and Corner tuning with live preview. |
| 🔄 **1-Tap Force Stop Launcher** | Built-in `com.bbk.launcher2` restart card with 2-tier fallback (Root `su` → identity-verified ordered broadcast `setShareIdentityEnabled(true)` to hooked launcher) and automatic return to Home. |
| 🌐 **4 Built-In Languages** | **Vietnamese · English · Chinese (Simplified &amp; Traditional) · Russian** — instant in-app switcher without changing system locale. |
| 👤 **Live GitHub Sync &amp; In-App Updater** | Real-time GitHub avatars, stats, and latest release checker (`ETag` + offline cache), `NEW` badge, **one-tap in-app APK download &amp; install**, plus **GitHub Actions** auto-release on `v*` tags. |

## 🧩 Dual-ROM Auto-Hook Architecture (`Os6Contract` + `Os5Contract`)

China ROMs ship `com.bbk.launcher2` while **Global OriginOS 6** ships **`com.android.launcher3`** with vivo's custom `gda..gdz` ProGuard/R8 dictionary. The module automatically resolves all four tiers with zero manual toggle:

1. **China OriginOS 7 Upstream**: verifies `WindowVTransition`, `u.j`, and `u.m.m(Object):int`; when present, upstream resolution runs untouched.
2. **China OriginOS 6 (`com.bbk.launcher2`)**: verified 51/51 symbol fast path on `16.0.0.811` (`n.n`, `n.k`, `n.j`, `n.p`, `n.l`, `n.a`, `n.d`, `f.j`).
3. **Global OriginOS 6 (`com.android.launcher3`)**: verified 51/51 symbol fast path on `16.0.0.830` (`gdt.gdm`, `gdt.gdj`, `gdt.gdi`, `gdt.gdo`, `gdt.gdk`, `gdt.gda`, `gdt.gdd`, `gdh.gdj`) + structural auto-discovery from `apptransition.sfanim.*` supporting custom `gd*` prefixes across other Global/CN `16.x` builds.
4. **OriginOS 5 (`com.bbk.launcher2` · `Os5Contract.java`)**: dedicated adapter for `com.bbk.launcher2.quickstepAppTransition.remote.*` (verified on `15.0.1.690`: `remote.b`, `j$c`, `LauncherAppTransition`, `mSpringParams[24]`, smart `unfilteredApps` target filtering, thread-safe `IconController`) + structural auto-discovery for other `15.x` builds.

## 📥 Installation

1. Download **`OriginGenie-3.2.3-OS5-6-7.apk`** from [GitHub Releases](https://github.com/huyzxr/OriginGenie-OS6/releases/latest) and install it.
2. Open **LSPosed → Modules → OriginGenie**, enable the module, and check **System Home Screen** (China ROM: `com.bbk.launcher2` · Global ROM: `com.android.launcher3` — both are pre-listed in recommended scope).
3. Open **OriginGenie**, pick your preferred preset, and tap **Force stop launcher** inside the app to apply right away.

## 🛠️ Build from Source

Requires JDK 17+, `apktool`, `aapt2`, Android SDK (`build-tools 36`, `platforms/android-36` &amp; `android-28`), and the original `OriginGenie-1.8.apk`:

```bash
git clone https://github.com/huyzxr/OriginGenie-OS6.git
cd OriginGenie-OS6
./build.sh /path/to/OriginGenie-1.8.apk
# Output: dist/OriginGenie-3.2.3-OS5-6-7.apk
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
