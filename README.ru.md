<div align="center">

<img src="art/banner.png" alt="OriginGenie OS6 — Анимация открытия и закрытия приложений Genie для OriginOS 6 и 7" width="100%">

# OriginGenie OS6

**Плавная анимация Genie — автоматическая поддержка Китайских (OriginOS 5/6/7 · `com.bbk.launcher2`) и Глобальных прошивок (OriginOS 6 Global · `com.android.launcher3`)**

[Tiếng Việt](README.md) · [English](README.en.md) · [简体中文](README.zh.md) · 🌐 **Русский**

[![Релиз](https://img.shields.io/github/v/release/huyzxr/OriginGenie-OS6?style=for-the-badge&color=6A45FF&label=%D0%A0%D0%B5%D0%BB%D0%B8%D0%B7)](https://github.com/huyzxr/OriginGenie-OS6/releases/latest)
[![Загрузки](https://img.shields.io/github/downloads/huyzxr/OriginGenie-OS6/total?style=for-the-badge&color=2D6BFF&label=%D0%97%D0%B0%D0%B3%D1%80%D1%83%D0%B7%D0%BA%D0%B8)](https://github.com/huyzxr/OriginGenie-OS6/releases)
[![Лицензия](https://img.shields.io/github/license/huyzxr/OriginGenie-OS6?style=for-the-badge&color=B43CF0&label=%D0%9B%D0%B8%D1%86%D0%B5%D0%BD%D0%B7%D0%B8%D1%8F)](LICENSE)
<br>
![ROM](https://img.shields.io/badge/ROM-CN%20OriginOS%205%C2%B76%C2%B77%20%7C%20Global%20OS%206-34C759?style=flat-square&logo=android&logoColor=white)
![LSPosed](https://img.shields.io/badge/LSPosed-System%20Launcher-FF9500?style=flat-square)
![Языки](https://img.shields.io/badge/%D0%AF%D0%B7%D1%8B%D0%BA%D0%B8-VI%20%C2%B7%20EN%20%C2%B7%20%E4%B8%AD%20%C2%B7%20RU-30B0C7?style=flat-square)

### [⬇️ Скачать последний APK](https://github.com/huyzxr/OriginGenie-OS6/releases/latest) · [🌐 Сайт и интерактивное демо](https://huyzxr.github.io/OriginGenie-OS6/?lang=ru)

</div>

---

**OriginGenie OS6** — порт и расширенная версия LSPosed-модуля **OriginGenie 1.8** (оригинал от `@proshiv85-byte` для OriginOS 7), который в **одном универсальном APK** автоматически определяет и перехватывает как **китайские прошивки (OriginOS 5, 6, 7 — `com.bbk.launcher2`)**, так и **глобальные прошивки (OriginOS 6 Global — `com.android.launcher3`)** на устройствах vivo / iQOO.

> 📱 Проверено на реальном байткоде: **OriginOS 6 CN** (`com.bbk.launcher2 16.0.0.811` · Android 16), **OriginOS 6 Global** (`com.android.launcher3 16.0.0.830` · Android 16 · `overseas=1`) и **OriginOS 5** (`com.bbk.launcher2 15.0.1.690` · Android 15) · LSPosed.

## ✨ Возможности

| | |
| :--- | :--- |
| 🌏 **Авто-хук CN и Global ROM** | Один APK поддерживает оба пакета лаунчера (`com.bbk.launcher2` для OriginOS 5/6/7 CN и `com.android.launcher3` для OriginOS 6 Global `16.0.0.830`): быстрый путь `gdt.gdm`/`gdh.gdj` + автопоиск словаря R8 `gda..gdz`, двойной scope LSPosed и перезапуск лаунчера. |
| 🌊 **Плавный эффект Genie** | Искажение окна по кривой Безье при открытии и закрытии с поддержкой прерывания анимации на лету. |
| 🧬 **Два режима: без оптимизации и с оптимизацией** | **Без оптимизации** — исходная анимация OriginGenie 1.8 без изменений; каждый релиз автоматически сравнивается с 1.8 (`test/verify_engine_unchanged.py`). **С оптимизацией** (по умолчанию) работает на отдельной копии (`Smooth*`) с **собственным рендерером EGL/GLES 3.0 (`GenieGl`)** полностью вне `RenderThread` лаунчера (нативное разрешение 1.0×, самотест и безопасный откат на HWUI), отдельной оптимизацией для **60 Гц** (`preferredFrameTimeline`, ADPF `≤ 10 мс`, холодный повторный захват 33 мс) и **144 Гц**, а также плавным сопровождением значка при свайпе (`SidewaysShift`). Переключается в приложении без перезапуска лаунчера. |
| ✨ **Совет и 2-сторонний переключатель SplashScreen** | Встроенная подсказка отключить **SplashScreen** для более красивой анимации Genie, переключатель с мгновенной двусторонней синхронизацией с **Параметрами разработчика** (`Settings.System["splash_screen_use_legacy_v2"]`, работает через лаунчер без Root или через Root `su`) и быстрый переход в Параметры разработчика. |
| 🎛️ **4 пресета и точные ползунки** | Мягкий / Стандарт / Быстрый / Эффектный, а также индивидуальная настройка скорости, изгиба, растяжения, высоты подскока и углов с живым предпросмотром. |
| 🔄 **Остановка лаунчера в 1 касание** | Перезапуск `com.bbk.launcher2` прямо из настроек с 2-уровневым резервом (Root `su` → broadcast с проверкой отправителя `setShareIdentityEnabled(true)` в лаунчер) и возвратом на рабочий стол. |
| 🌐 **4 встроенных языка** | **Вьетнамский · Английский · Китайский (упр. и трад.) · Русский** — переключение прямо в приложении. |
| 👤 **GitHub Live и обновление в приложении** | Живые профили авторов, статистика и проверка релизов через GitHub API (`ETag` + офлайн-кеш), значок `НОВАЯ`, **прямая загрузка и установка APK внутри приложения**, а также автосборка релизов через **GitHub Actions** по тегу `v*`. |

## 📥 Установка

1. Скачайте **`OriginGenie-3.2.3-OS5-6-7.apk`** в [GitHub Releases](https://github.com/huyzxr/OriginGenie-OS6/releases/latest) и установите.
2. Откройте **LSPosed → Модули → OriginGenie**, включите модуль и выберите **Системный рабочий стол** (CN: `com.bbk.launcher2` · Global: `com.android.launcher3`).
3. Откройте **OriginGenie**, выберите пресет и нажмите **Остановить лаунчер** внутри приложения.

## 🛠️ Сборка из исходников

```bash
git clone https://github.com/huyzxr/OriginGenie-OS6.git
cd OriginGenie-OS6
./build.sh /path/to/OriginGenie-1.8.apk
# Результат: dist/OriginGenie-3.2.3-OS5-6-7.apk
```

## 👤 Авторы и благодарности

<table>
  <tr>
    <td><a href="https://github.com/huyzxr"><img src="https://github.com/huyzxr.png?size=160" width="76" alt="huyzxr"></a></td>
    <td><b><a href="https://github.com/huyzxr">@huyzxr</a></b> — <i>Порт на OriginOS 6 и доработки</i><br>OriginGenie-OS6 · <a href="https://github.com/huyzxr/OriginManager">OriginManager</a> · <a href="https://github.com/huyzxr/vivo-iqoo-thermal-killer">vivo/iQOO Thermal Killer</a> · <a href="https://github.com/huyzxr/SmoothOrigin">SmoothOrigin</a></td>
  </tr>
  <tr>
    <td><a href="https://github.com/proshiv85-byte"><img src="https://github.com/proshiv85-byte.png?size=160" width="76" alt="proshiv85-byte"></a></td>
    <td><b><a href="https://github.com/proshiv85-byte">rDev (@proshiv85-byte)</a></b> — <i>Автор оригинала (OriginOS 7)</i><br>Оригинальный репозиторий: <a href="https://github.com/proshiv85-byte/OriginGenie">proshiv85-byte/OriginGenie</a></td>
  </tr>
</table>

Если проект оказался полезен, поставьте ⭐ обоим репозиториям!

## 📄 Лицензия

Код порта, дополнительные модули, переводы и сайт распространяются по лицензии [MIT](LICENSE). Благодарность автору оригинального **[OriginGenie](https://github.com/proshiv85-byte/OriginGenie)** для OriginOS 7 — **rDev ([@proshiv85-byte](https://github.com/proshiv85-byte))**.
