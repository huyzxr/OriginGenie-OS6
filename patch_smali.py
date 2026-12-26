#!/usr/bin/env python3
"""Applies minimal, verified smali & resource patches to OriginGenie-1.8 for OriginOS 6 support."""
import pathlib
import re
import sys

apk_dir = pathlib.Path(sys.argv[1])
lc_path = apk_dir / "smali/io/github/genie/originos/LauncherContract.smali"
strings_path = apk_dir / "res/values/strings.xml"
yml_path = apk_dir / "apktool.yml"

# 1. Patch LauncherContract.smali
src = lc_path.read_text(encoding="utf-8")

# 1a. Relax 'private final' on instance fields to package-private so Os6Contract can populate them
src_new, field_count = re.subn(
    r"^\.field private final ([A-Za-z0-9_]+:)",
    r".field \1",
    src,
    flags=re.MULTILINE,
)
assert field_count >= 45, f"Expected >=45 instance fields relaxed, got {field_count}"
src = src_new

# 1b. Hook constructor right after transactionType is initialized to delegate to Os6Contract.resolve()
ctor_anchor = "    iput-object v5, v1, Lio/github/genie/originos/LauncherContract;->transactionType:Ljava/lang/Class;\n"
assert src.count(ctor_anchor) == 1, "Constructor anchor not uniquely found"
ctor_patch = ctor_anchor + """
    # OriginOS 6 & dynamic launcher contract resolver (returns false on OriginOS 7)
    iget-object v6, v1, Lio/github/genie/originos/LauncherContract;->loader:Ljava/lang/ClassLoader;

    invoke-static {v1, v6}, Lio/github/genie/originos/Os6Contract;->resolve(Lio/github/genie/originos/LauncherContract;Ljava/lang/ClassLoader;)Z

    move-result v6

    if-eqz v6, :os7_contract

    return-void

    :os7_contract
"""
src = src.replace(ctor_anchor, ctor_patch, 1)

# 1c. Make pace$scale() null-safe for optional OS 7 fields (valueDuration, valueLateDuration)
pace_anchor = """.method private static final pace$scale(Ljava/util/ArrayList;Ljava/lang/reflect/Field;Ljava/lang/Object;F)V
    .locals 1
    .annotation system Ldalvik/annotation/Signature;
        value = {
            "(",
            "Ljava/util/ArrayList<",
            "Lkotlin/jvm/functions/Function0<",
            "Lkotlin/Unit;",
            ">;>;",
            "Ljava/lang/reflect/Field;",
            "Ljava/lang/Object;",
            "F)V"
        }
    .end annotation

    .line 198
    invoke-virtual {p1, p2}, Ljava/lang/reflect/Field;->getFloat(Ljava/lang/Object;)F"""
assert src.count(pace_anchor) == 1, "pace$scale anchor not uniquely found"
pace_patch = pace_anchor.replace(
    "    .line 198\n    invoke-virtual {p1, p2}, Ljava/lang/reflect/Field;->getFloat(Ljava/lang/Object;)F",
    "    if-nez p1, :field_present\n\n    return-void\n\n    :field_present\n    .line 198\n    invoke-virtual {p1, p2}, Ljava/lang/reflect/Field;->getFloat(Ljava/lang/Object;)F",
    1,
)
src = src.replace(pace_anchor, pace_patch, 1)

# 1d. Make spring() treat null valueModel as model 0 (physical spring) on OriginOS 6
spring_anchor = """    .line 222
    iget-object v0, p0, Lio/github/genie/originos/LauncherContract;->valueModel:Ljava/lang/reflect/Field;

    invoke-virtual {v0, p1}, Ljava/lang/reflect/Field;->getInt(Ljava/lang/Object;)I

    move-result v0

    if-nez v0, :cond_0

    new-instance v1, Lio/github/genie/originos/SpringSpec;"""
assert src.count(spring_anchor) == 1, "spring() anchor not uniquely found"
spring_patch = """    .line 222
    iget-object v0, p0, Lio/github/genie/originos/LauncherContract;->valueModel:Ljava/lang/reflect/Field;

    if-eqz v0, :os6_physical_spring

    invoke-virtual {v0, p1}, Ljava/lang/reflect/Field;->getInt(Ljava/lang/Object;)I

    move-result v0

    if-nez v0, :cond_0

    :os6_physical_spring
    new-instance v1, Lio/github/genie/originos/SpringSpec;"""
src = src.replace(spring_anchor, spring_patch, 1)

# 1d2. Dispatch OriginOS 5 runtime adapters in LauncherContract.smali when Os5Contract is active
OS5_HOOKS = [
    (
        "delayIcon(Ljava/lang/Object;)Lkotlin/jvm/functions/Function0;",
        "invoke-static {p0, p1}, Lio/github/genie/originos/Os5Contract;->delayIcon(Lio/github/genie/originos/LauncherContract;Ljava/lang/Object;)Lkotlin/jvm/functions/Function0;",
        "move-result-object v0\n\n    return-object v0",
    ),
    (
        "delayReversalIcon(Ljava/lang/Object;)V",
        "invoke-static {p0, p1}, Lio/github/genie/originos/Os5Contract;->delayReversalIcon(Lio/github/genie/originos/LauncherContract;Ljava/lang/Object;)V",
        "return-void",
    ),
    (
        "flyingIcon()Lio/github/genie/originos/FlyingIcon;",
        "invoke-static {p0}, Lio/github/genie/originos/Os5Contract;->flyingIcon(Lio/github/genie/originos/LauncherContract;)Lio/github/genie/originos/FlyingIcon;",
        "move-result-object v0\n\n    return-object v0",
    ),
    (
        "holdIcon(Ljava/lang/Object;)Lkotlin/jvm/functions/Function0;",
        "invoke-static {p0, p1}, Lio/github/genie/originos/Os5Contract;->holdIcon(Lio/github/genie/originos/LauncherContract;Ljava/lang/Object;)Lkotlin/jvm/functions/Function0;",
        "move-result-object v0\n\n    return-object v0",
    ),
    (
        "isIconScene(Ljava/lang/Object;)Z",
        "invoke-static {p0, p1}, Lio/github/genie/originos/Os5Contract;->isIconScene(Lio/github/genie/originos/LauncherContract;Ljava/lang/Object;)Z",
        "move-result v0\n\n    return v0",
    ),
    (
        "launch(Ljava/lang/Object;F)Lio/github/genie/originos/LauncherContract$Launch;",
        "invoke-static {p0, p1, p2}, Lio/github/genie/originos/Os5Contract;->launch(Lio/github/genie/originos/LauncherContract;Ljava/lang/Object;F)Lio/github/genie/originos/LauncherContract$Launch;",
        "move-result-object v0\n\n    return-object v0",
    ),
    (
        "launcherSurface()Landroid/view/SurfaceControl;",
        "invoke-static {p0}, Lio/github/genie/originos/Os5Contract;->launcherSurface(Lio/github/genie/originos/LauncherContract;)Landroid/view/SurfaceControl;",
        "move-result-object v0\n\n    return-object v0",
    ),
    (
        "pace(Ljava/lang/Object;F)Lkotlin/jvm/functions/Function0;",
        "invoke-static {p0, p1, p2}, Lio/github/genie/originos/Os5Contract;->pace(Lio/github/genie/originos/LauncherContract;Ljava/lang/Object;F)Lkotlin/jvm/functions/Function0;",
        "move-result-object v0\n\n    return-object v0",
    ),
    (
        "reversalLeg(Ljava/lang/Object;)Lio/github/genie/originos/LegSpec;",
        "invoke-static {p0, p1}, Lio/github/genie/originos/Os5Contract;->reversalLeg(Lio/github/genie/originos/LauncherContract;Ljava/lang/Object;)Lio/github/genie/originos/LegSpec;",
        "move-result-object v0\n\n    return-object v0",
    ),
    (
        "window(Ljava/lang/Object;)Lio/github/genie/originos/LauncherContract$Window;",
        "invoke-static {p0, p1}, Lio/github/genie/originos/Os5Contract;->window(Lio/github/genie/originos/LauncherContract;Ljava/lang/Object;)Lio/github/genie/originos/LauncherContract$Window;",
        "move-result-object v0\n\n    return-object v0",
    ),
]

for sig, call_insn, ret_insn in OS5_HOOKS:
    pat = re.compile(
        r"(\.method public final "
        + re.escape(sig)
        + r"\n    \.locals \d+\n(?:    \.annotation[\s\S]*?    \.end annotation\n)?)"
    )
    matches = list(pat.finditer(src))
    assert len(matches) == 1, f"Expected 1 match for {sig}, got {len(matches)}"
    lbl = ":not_os5_" + sig.split("(")[0]
    guard = (
        "\n    invoke-static {p0}, Lio/github/genie/originos/Os5Contract;->isActive(Lio/github/genie/originos/LauncherContract;)Z\n\n"
        "    move-result v0\n\n"
        f"    if-eqz v0, {lbl}\n\n"
        f"    {call_insn}\n\n"
        f"    {ret_insn}\n\n"
        f"    {lbl}\n"
    )
    m = matches[0]
    src = src[: m.end()] + guard + src[m.end() :]

lc_path.write_text(src, encoding="utf-8")

# 1e. Patch SettingsActivity.smali:
#     - attachBaseContext() -> AppLocale.wrap()
#     - header row -> AppLocale.addHeader(v7, v1)
#     - bottom -> ForceStopLauncher.attach(v13)
settings_path = apk_dir / "smali/io/github/genie/originos/SettingsActivity.smali"
s_src = settings_path.read_text(encoding="utf-8")

header_anchor = """    invoke-virtual {v1, v2, v4, v5, v6}, Landroid/widget/TextView;->setPadding(IIII)V

    check-cast v1, Landroid/view/View;

    invoke-virtual {v7, v1}, Landroid/widget/LinearLayout;->addView(Landroid/view/View;)V

    .line 112
    new-instance v1, Lio/github/genie/originos/Preview;"""
assert s_src.count(header_anchor) == 1, "SettingsActivity title header anchor not uniquely found"
header_patch = """    invoke-virtual {v1, v2, v4, v5, v6}, Landroid/widget/TextView;->setPadding(IIII)V

    check-cast v1, Landroid/view/View;

    invoke-static {v7, v1}, Lio/github/genie/originos/AppLocale;->addHeader(Landroid/widget/LinearLayout;Landroid/view/View;)V

    .line 112
    new-instance v1, Lio/github/genie/originos/Preview;"""
s_src = s_src.replace(header_anchor, header_patch, 1)

settings_anchor = """    check-cast v1, Landroid/view/View;

    invoke-virtual {v13, v1}, Landroid/widget/LinearLayout;->addView(Landroid/view/View;)V

    .line 147
    new-instance v1, Lio/github/genie/originos/SettingsActivity$content$13;"""
assert s_src.count(settings_anchor) == 1, "SettingsActivity hint anchor not uniquely found"
settings_patch = """    check-cast v1, Landroid/view/View;

    invoke-virtual {v13, v1}, Landroid/widget/LinearLayout;->addView(Landroid/view/View;)V

    invoke-static {v13}, Lio/github/genie/originos/ForceStopLauncher;->attach(Landroid/widget/LinearLayout;)V

    invoke-static {v13}, Lio/github/genie/originos/AuthorGitHub;->attach(Landroid/widget/LinearLayout;)V

    .line 147
    new-instance v1, Lio/github/genie/originos/SettingsActivity$content$13;"""
s_src = s_src.replace(settings_anchor, settings_patch, 1)

on_start_anchor = """    invoke-virtual {v0, p0}, Lio/github/genie/originos/HomeStore$Companion;->ask(Landroid/content/Context;)V

    return-void
.end method"""
assert s_src.count(on_start_anchor) == 1, "SettingsActivity onStart anchor not uniquely found"
on_start_patch = """    invoke-virtual {v0, p0}, Lio/github/genie/originos/HomeStore$Companion;->ask(Landroid/content/Context;)V

    check-cast p0, Landroid/app/Activity;

    invoke-static {p0}, Lio/github/genie/originos/AuthorGitHub;->onStart(Landroid/app/Activity;)V

    return-void
.end method"""
s_src = s_src.replace(on_start_anchor, on_start_patch, 1)

on_stop_anchor = """    .line 60
    invoke-super {p0}, Landroid/app/Activity;->onStop()V

    return-void
.end method"""
assert s_src.count(on_stop_anchor) == 1, "SettingsActivity onStop anchor not uniquely found"
on_stop_patch = """    .line 60
    invoke-static {p0}, Lio/github/genie/originos/AuthorGitHub;->onStop(Landroid/app/Activity;)V

    invoke-super {p0}, Landroid/app/Activity;->onStop()V

    return-void
.end method"""
s_src = s_src.replace(on_stop_anchor, on_stop_patch, 1)

extra_methods = """
.method protected attachBaseContext(Landroid/content/Context;)V
    .locals 0

    invoke-static {p1}, Lio/github/genie/originos/AppLocale;->wrap(Landroid/content/Context;)Landroid/content/Context;

    move-result-object p1

    invoke-super {p0, p1}, Landroid/app/Activity;->attachBaseContext(Landroid/content/Context;)V

    return-void
.end method

.method protected onDestroy()V
    .locals 0

    invoke-static {p0}, Lio/github/genie/originos/AuthorGitHub;->onDestroy(Landroid/app/Activity;)V

    invoke-super {p0}, Landroid/app/Activity;->onDestroy()V

    return-void
.end method
"""
assert ".method protected attachBaseContext(" not in s_src
assert ".method protected onDestroy(" not in s_src
s_src = s_src + extra_methods
settings_path.write_text(s_src, encoding="utf-8")

# 1g. Add INTERNET permission to AndroidManifest.xml for real-time GitHub profile/avatar/release sync
manifest_path = apk_dir / "AndroidManifest.xml"
mf = manifest_path.read_text(encoding="utf-8")
if "android.permission.INTERNET" not in mf:
    assert "<application " in mf
    mf = mf.replace(
        "<application ",
        '<uses-permission android:name="android.permission.INTERNET"/>\n    <application ',
        1,
    )
    manifest_path.write_text(mf, encoding="utf-8")

# 1f. Patch HomePicture.smali so com.bbk.launcher2 registers the non-root force-stop receiver
hp_path = apk_dir / "smali/io/github/genie/originos/HomePicture.smali"
hp_src = hp_path.read_text(encoding="utf-8")
hp_anchor = """    .line 73
    invoke-virtual {p1, v0, p0, v1}, Landroid/content/Context;->registerReceiver(Landroid/content/BroadcastReceiver;Landroid/content/IntentFilter;I)Landroid/content/Intent;

    return-void"""
assert hp_src.count(hp_anchor) == 1, "HomePicture.register anchor not uniquely found"
hp_patch = """    .line 73
    invoke-virtual {p1, v0, p0, v1}, Landroid/content/Context;->registerReceiver(Landroid/content/BroadcastReceiver;Landroid/content/IntentFilter;I)Landroid/content/Intent;

    invoke-static {p1}, Lio/github/genie/originos/ForceStopLauncher;->registerReceiver(Landroid/content/Context;)V

    return-void"""
hp_path.write_text(hp_src.replace(hp_anchor, hp_patch, 1), encoding="utf-8")

# 2. Update default English strings and write full VI, RU, ZH-CN, ZH-TW translations
strings = strings_path.read_text(encoding="utf-8")
old_desc = "Genie app open/close animation for the OriginOS 7 launcher"
new_desc = "Genie app open/close animation for OriginOS 5, 6 &amp; 7 launcher"
assert old_desc in strings, "Expected description string not found"
extra_en = """    <string name="force_stop_launcher">Force stop launcher</string>
    <string name="force_stop_note">Restarts the system launcher and returns to the home screen. Useful after updating the module or if an animation gets stuck.</string>
    <string name="force_stop_done">Launcher stopped, restarting…</string>
    <string name="force_stop_failed">Could not stop launcher. Grant OriginGenie root access or enable the module in LSPosed first.</string>
    <string name="lang_title">Language</string>
    <string name="lang_system">Follow system</string>
    <string name="gh_author">Author</string>
    <string name="gh_view_profile">GitHub</string>
    <string name="gh_source">GitHub source</string>
    <string name="gh_repo_title">Repository</string>
    <string name="gh_release_title">Releases</string>
    <string name="gh_website_title">Project page</string>
    <string name="gh_repos_count">%1$d repos</string>
    <string name="gh_followers_count">%1$d followers</string>
    <string name="gh_following_count">%1$d following</string>
    <string name="gh_loading">Connecting to GitHub…</string>
    <string name="gh_release_line">%1$s · %2$s · installed %3$s</string>
    <string name="gh_release_none">Installed %1$s</string>
    <string name="gh_new_badge">NEW</string>
    <string name="gh_sync_at">Live synced · %1$s</string>
    <string name="gh_sync_never">Tap to sync with GitHub</string>
    <string name="gh_browser_fail">No browser available</string>
    <string name="gh_role_port">OriginOS 5 &amp; 6 port</string>
    <string name="gh_role_orig">Original author · OS 7</string>
    <string name="gh_orig_repo_title">Original repository (OS 7)</string>
</resources>"""
assert "</resources>" in strings
strings = strings.replace(old_desc, new_desc, 1).replace("</resources>", extra_en, 1)
strings_path.write_text(strings, encoding="utf-8")

LOCALES = {
    "values-vi": """<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name">OriginGenie</string>
    <string name="bend">Độ uốn cong</string>
    <string name="bend_closing">Dùng khi đóng</string>
    <string name="bend_opening">Dùng khi mở</string>
    <string name="both">Cửa sổ</string>
    <string name="closing">Khi đóng ứng dụng</string>
    <string name="corners">Bo góc</string>
    <string name="description">Hiệu ứng mở/đóng ứng dụng kiểu Genie cho trình khởi chạy OriginOS 5, 6 &amp; 7</string>
    <string name="disconnected">Trình khởi chạy chưa thể đọc các cài đặt này. Hãy bật mô-đun này trong LSPosed cho trình khởi chạy hệ thống, sau đó mở lại màn hình này.</string>
    <string name="dramatic">Mạnh</string>
    <string name="genie">Hiệu ứng Genie</string>
    <string name="hint">Thay đổi sẽ có hiệu lực ở lần mở hoặc đóng ứng dụng tiếp theo. Dấu chấm trên mỗi thanh trượt đánh dấu mức 100%.</string>
    <string name="lift">Độ nảy sau khi vuốt</string>
    <string name="opening">Khi mở ứng dụng</string>
    <string name="percent">%1$d%%</string>
    <string name="preview">Xem trước hiệu ứng</string>
    <string name="snappy">Nhanh</string>
    <string name="speed">Tốc độ</string>
    <string name="standard">Chuẩn</string>
    <string name="stretch">Độ kéo giãn</string>
    <string name="subtle">Nhẹ</string>
    <string name="tap">Nhấn vào một biểu tượng để xem trước</string>
    <string name="title">OriginGenie</string>
    <string name="force_stop_launcher">Buộc dừng launcher</string>
    <string name="force_stop_note">Khởi động lại trình khởi chạy hệ thống và quay về màn hình chính. Dùng sau khi cập nhật mô-đun hoặc khi hiệu ứng bị đứng.</string>
    <string name="force_stop_done">Đã dừng launcher, đang khởi động lại…</string>
    <string name="force_stop_failed">Không thể dừng launcher. Hãy cấp quyền root cho OriginGenie hoặc bật mô-đun trong LSPosed trước.</string>
    <string name="lang_title">Ngôn ngữ</string>
    <string name="lang_system">Theo hệ thống</string>
    <string name="gh_author">Tác giả</string>
    <string name="gh_view_profile">GitHub</string>
    <string name="gh_source">Nguồn GitHub</string>
    <string name="gh_repo_title">Kho mã nguồn</string>
    <string name="gh_release_title">Bản phát hành</string>
    <string name="gh_website_title">Trang giới thiệu</string>
    <string name="gh_repos_count">%1$d kho</string>
    <string name="gh_followers_count">%1$d người theo dõi</string>
    <string name="gh_following_count">Đang theo dõi %1$d</string>
    <string name="gh_loading">Đang tải từ GitHub…</string>
    <string name="gh_release_line">%1$s · %2$s · đang cài %3$s</string>
    <string name="gh_release_none">Đang cài %1$s</string>
    <string name="gh_new_badge">MỚI</string>
    <string name="gh_sync_at">Đồng bộ trực tiếp · %1$s</string>
    <string name="gh_sync_never">Nhấn để đồng bộ từ GitHub</string>
    <string name="gh_browser_fail">Không tìm thấy trình duyệt</string>
    <string name="gh_role_port">Port OriginOS 5 &amp; 6</string>
    <string name="gh_role_orig">Tác giả gốc · OS 7</string>
    <string name="gh_orig_repo_title">Kho gốc (OriginOS 7)</string>
</resources>
""",
    "values-ru": """<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name">OriginGenie</string>
    <string name="bend">Изгиб</string>
    <string name="bend_closing">При закрытии</string>
    <string name="bend_opening">При открытии</string>
    <string name="both">Окно</string>
    <string name="closing">Закрытие приложения</string>
    <string name="corners">Скругление углов</string>
    <string name="description">Анимация открытия и закрытия приложений «Джинн» для лаунчера OriginOS 5, 6 и 7</string>
    <string name="disconnected">Лаунчер пока не может прочитать эти настройки. Включите этот модуль в LSPosed для системного лаунчера и откройте экран снова.</string>
    <string name="dramatic">Ярко</string>
    <string name="genie">Анимация «Джинн»</string>
    <string name="hint">Изменения вступят в силу при следующем открытии или закрытии приложения. Точка на ползунке обозначает 100%.</string>
    <string name="lift">Высота после смахивания</string>
    <string name="opening">Открытие приложения</string>
    <string name="percent">%1$d%%</string>
    <string name="preview">Предпросмотр анимации</string>
    <string name="snappy">Быстро</string>
    <string name="speed">Скорость</string>
    <string name="standard">Обычно</string>
    <string name="stretch">Растяжение</string>
    <string name="subtle">Мягко</string>
    <string name="tap">Нажмите на значок, чтобы посмотреть анимацию</string>
    <string name="title">OriginGenie</string>
    <string name="force_stop_launcher">Остановить лаунчер</string>
    <string name="force_stop_note">Перезапускает системный лаунчер и возвращает на главный экран. Полезно после обновления модуля или при зависании анимации.</string>
    <string name="force_stop_done">Лаунчер остановлен, перезапуск…</string>
    <string name="force_stop_failed">Не удалось остановить лаунчер. Предоставьте OriginGenie root-доступ или сначала включите модуль в LSPosed.</string>
    <string name="lang_title">Язык</string>
    <string name="lang_system">Как в системе</string>
    <string name="gh_author">Автор</string>
    <string name="gh_view_profile">GitHub</string>
    <string name="gh_source">Исходный код GitHub</string>
    <string name="gh_repo_title">Репозиторий</string>
    <string name="gh_release_title">Релизы</string>
    <string name="gh_website_title">Страница проекта</string>
    <string name="gh_repos_count">%1$d репо</string>
    <string name="gh_followers_count">%1$d подписч.</string>
    <string name="gh_following_count">Подписки: %1$d</string>
    <string name="gh_loading">Загрузка с GitHub…</string>
    <string name="gh_release_line">%1$s · %2$s · уст. %3$s</string>
    <string name="gh_release_none">Установлена %1$s</string>
    <string name="gh_new_badge">НОВАЯ</string>
    <string name="gh_sync_at">Синхронизировано · %1$s</string>
    <string name="gh_sync_never">Нажмите для синхронизации</string>
    <string name="gh_browser_fail">Браузер не найден</string>
    <string name="gh_role_port">Порт OriginOS 5 и 6</string>
    <string name="gh_role_orig">Автор оригинала · OS 7</string>
    <string name="gh_orig_repo_title">Оригинальный репо (OS 7)</string>
</resources>
""",
    "values-zh": """<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name">OriginGenie</string>
    <string name="bend">弯曲度</string>
    <string name="bend_closing">关闭时启用</string>
    <string name="bend_opening">打开时启用</string>
    <string name="both">窗口</string>
    <string name="closing">关闭应用</string>
    <string name="corners">圆角大小</string>
    <string name="description">适用于 OriginOS 5、6 和 7 桌面的神奇效果应用打开/关闭动画</string>
    <string name="disconnected">桌面暂时无法读取这些设置。请在 LSPosed 中为系统桌面启用此模块，然后重新打开此页面。</string>
    <string name="dramatic">夸张</string>
    <string name="genie">神奇效果动画</string>
    <string name="hint">更改将在下次打开或关闭应用时生效。每个滑块上的圆点表示 100%。</string>
    <string name="lift">上滑回弹高度</string>
    <string name="opening">打开应用</string>
    <string name="percent">%1$d%%</string>
    <string name="preview">动画预览</string>
    <string name="snappy">轻快</string>
    <string name="speed">速度</string>
    <string name="standard">标准</string>
    <string name="stretch">拉伸度</string>
    <string name="subtle">轻柔</string>
    <string name="tap">点击图标预览对应位置的动画</string>
    <string name="title">OriginGenie</string>
    <string name="force_stop_launcher">强行停止桌面</string>
    <string name="force_stop_note">重启系统桌面并返回主屏幕。更新模块后或动画卡住时可使用。</string>
    <string name="force_stop_done">已停止桌面，正在重启…</string>
    <string name="force_stop_failed">无法停止桌面。请先授予 OriginGenie Root 权限，或在 LSPosed 中启用模块。</string>
    <string name="lang_title">语言</string>
    <string name="lang_system">跟随系统</string>
    <string name="gh_author">作者</string>
    <string name="gh_view_profile">GitHub</string>
    <string name="gh_source">GitHub 源码</string>
    <string name="gh_repo_title">代码仓库</string>
    <string name="gh_release_title">发布版本</string>
    <string name="gh_website_title">项目主页</string>
    <string name="gh_repos_count">%1$d 仓库</string>
    <string name="gh_followers_count">%1$d 关注者</string>
    <string name="gh_following_count">正在关注 %1$d</string>
    <string name="gh_loading">正在同步 GitHub…</string>
    <string name="gh_release_line">%1$s · %2$s · 当前 %3$s</string>
    <string name="gh_release_none">当前版本 %1$s</string>
    <string name="gh_new_badge">新版</string>
    <string name="gh_sync_at">实时同步 · %1$s</string>
    <string name="gh_sync_never">点击从 GitHub 同步</string>
    <string name="gh_browser_fail">未找到浏览器</string>
    <string name="gh_role_port">OriginOS 5 &amp; 6 移植</string>
    <string name="gh_role_orig">原作者 · OS 7</string>
    <string name="gh_orig_repo_title">原版仓库（OriginOS 7）</string>
</resources>
""",
    "values-zh-rTW": """<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name">OriginGenie</string>
    <string name="bend">彎曲度</string>
    <string name="bend_closing">關閉時啟用</string>
    <string name="bend_opening">開啟時啟用</string>
    <string name="both">視窗</string>
    <string name="closing">關閉應用程式</string>
    <string name="corners">圓角大小</string>
    <string name="description">適用於 OriginOS 5、6 與 7 桌面的神奇效果應用程式開啟/關閉動畫</string>
    <string name="disconnected">桌面暫時無法讀取這些設定。請在 LSPosed 中為系統桌面啟用此模組，然後重新開啟此頁面。</string>
    <string name="dramatic">誇張</string>
    <string name="genie">神奇效果動畫</string>
    <string name="hint">變更將於下次開啟或關閉應用程式時生效。每個滑桿上的圓點代表 100%。</string>
    <string name="lift">上滑回彈高度</string>
    <string name="opening">開啟應用程式</string>
    <string name="percent">%1$d%%</string>
    <string name="preview">動畫預覽</string>
    <string name="snappy">輕快</string>
    <string name="speed">速度</string>
    <string name="standard">標準</string>
    <string name="stretch">拉伸度</string>
    <string name="subtle">輕柔</string>
    <string name="tap">點擊圖示預覽對應位置的動畫</string>
    <string name="title">OriginGenie</string>
    <string name="force_stop_launcher">強制停止桌面</string>
    <string name="force_stop_note">重新啟動系統桌面並返回主畫面。更新模組後或動畫卡住時可使用。</string>
    <string name="force_stop_done">已停止桌面，正在重新啟動…</string>
    <string name="force_stop_failed">無法停止桌面。請先授予 OriginGenie Root 權限，或在 LSPosed 中啟用模組。</string>
    <string name="lang_title">語言</string>
    <string name="lang_system">跟隨系統</string>
    <string name="gh_author">作者</string>
    <string name="gh_view_profile">GitHub</string>
    <string name="gh_source">GitHub 原始碼</string>
    <string name="gh_repo_title">程式碼倉庫</string>
    <string name="gh_release_title">發行版本</string>
    <string name="gh_website_title">專案主頁</string>
    <string name="gh_repos_count">%1$d 倉庫</string>
    <string name="gh_followers_count">%1$d 追蹤者</string>
    <string name="gh_following_count">追蹤中 %1$d</string>
    <string name="gh_loading">正在同步 GitHub…</string>
    <string name="gh_release_line">%1$s · %2$s · 目前 %3$s</string>
    <string name="gh_release_none">目前版本 %1$s</string>
    <string name="gh_new_badge">新版</string>
    <string name="gh_sync_at">即時同步 · %1$s</string>
    <string name="gh_sync_never">點擊從 GitHub 同步</string>
    <string name="gh_browser_fail">找不到瀏覽器</string>
    <string name="gh_role_port">OriginOS 5 &amp; 6 移植</string>
    <string name="gh_role_orig">原作者 · OS 7</string>
    <string name="gh_orig_repo_title">原版倉庫（OriginOS 7）</string>
</resources>
""",
}

for folder, content in LOCALES.items():
    d = apk_dir / "res" / folder
    d.mkdir(parents=True, exist_ok=True)
    (d / "strings.xml").write_text(content, encoding="utf-8")

public_path = apk_dir / "res/values/public.xml"
pub = public_path.read_text(encoding="utf-8")
extra_pub = """    <public type="string" name="force_stop_launcher" id="0x7f040017" />
    <public type="string" name="force_stop_note" id="0x7f040018" />
    <public type="string" name="force_stop_done" id="0x7f040019" />
    <public type="string" name="force_stop_failed" id="0x7f04001a" />
    <public type="string" name="lang_title" id="0x7f04001b" />
    <public type="string" name="lang_system" id="0x7f04001c" />
    <public type="string" name="gh_author" id="0x7f04001d" />
    <public type="string" name="gh_view_profile" id="0x7f04001e" />
    <public type="string" name="gh_source" id="0x7f04001f" />
    <public type="string" name="gh_repo_title" id="0x7f040020" />
    <public type="string" name="gh_release_title" id="0x7f040021" />
    <public type="string" name="gh_website_title" id="0x7f040022" />
    <public type="string" name="gh_repos_count" id="0x7f040023" />
    <public type="string" name="gh_followers_count" id="0x7f040024" />
    <public type="string" name="gh_following_count" id="0x7f040025" />
    <public type="string" name="gh_loading" id="0x7f040026" />
    <public type="string" name="gh_release_line" id="0x7f040027" />
    <public type="string" name="gh_release_none" id="0x7f040028" />
    <public type="string" name="gh_new_badge" id="0x7f040029" />
    <public type="string" name="gh_sync_at" id="0x7f04002a" />
    <public type="string" name="gh_sync_never" id="0x7f04002b" />
    <public type="string" name="gh_browser_fail" id="0x7f04002c" />
    <public type="string" name="gh_role_port" id="0x7f04002d" />
    <public type="string" name="gh_role_orig" id="0x7f04002e" />
    <public type="string" name="gh_orig_repo_title" id="0x7f04002f" />
</resources>"""
assert "</resources>" in pub
public_path.write_text(pub.replace("</resources>", extra_pub, 1), encoding="utf-8")

# 2b. Debian aapt2 2.19 requires @color reference instead of raw hex on android:windowBackground
for sub, hex_val in (("values", "#f2f2f2"), ("values-night", "#000000")):
    style_file = apk_dir / "res" / sub / "styles.xml"
    st = style_file.read_text(encoding="utf-8")
    target_item = f'<item name="android:windowBackground">{hex_val}</item>'
    assert target_item in st, f"Missing {target_item} in {style_file}"
    style_file.write_text(
        st.replace(target_item, '<item name="android:windowBackground">@color/window_bg</item>', 1),
        encoding="utf-8",
    )
    (apk_dir / "res" / sub / "colors.xml").write_text(
        f'<?xml version="1.0" encoding="utf-8"?>\n<resources>\n    <color name="window_bg">{hex_val}</color>\n</resources>\n',
        encoding="utf-8",
    )

# 3. Bump version metadata cleanly
yml = yml_path.read_text(encoding="utf-8")
yml = re.sub(r"versionCode:\s*9\b", "versionCode: 11", yml)
yml = re.sub(r"versionName:\s*1\.8\b", "versionName: 1.8.1-os56", yml)
yml_path.write_text(yml, encoding="utf-8")

print(f"Patched LauncherContract.smali ({field_count} fields), strings.xml, styles/colors, and apktool.yml successfully.")
