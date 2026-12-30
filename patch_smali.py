#!/usr/bin/env python3
"""Applies minimal, verified smali & resource patches to OriginGenie-1.8 for OriginOS 6 support."""
import os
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

# 1d3. Add direct field-binding constructor on LauncherContract$Springs.smali (zero Unsafe, works on CN & Global OS 6)
springs_path = apk_dir / "smali/io/github/genie/originos/LauncherContract$Springs.smali"
sp_src = springs_path.read_text(encoding="utf-8")
springs_ctor = """
.method constructor <init>(Lio/github/genie/originos/LauncherContract;Ljava/lang/Class;Ljava/lang/Class;Ljava/lang/reflect/Field;Ljava/lang/reflect/Field;Ljava/lang/reflect/Field;Ljava/lang/reflect/Field;Ljava/lang/reflect/Field;Ljava/lang/reflect/Field;Ljava/util/List;)V
    .locals 0

    iput-object p1, p0, Lio/github/genie/originos/LauncherContract$Springs;->this$0:Lio/github/genie/originos/LauncherContract;

    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    iput-object p2, p0, Lio/github/genie/originos/LauncherContract$Springs;->owner:Ljava/lang/Class;

    iput-object p3, p0, Lio/github/genie/originos/LauncherContract$Springs;->rects:Ljava/lang/Class;

    iput-object p4, p0, Lio/github/genie/originos/LauncherContract$Springs;->rect:Ljava/lang/reflect/Field;

    iput-object p5, p0, Lio/github/genie/originos/LauncherContract$Springs;->alpha:Ljava/lang/reflect/Field;

    iput-object p6, p0, Lio/github/genie/originos/LauncherContract$Springs;->radius:Ljava/lang/reflect/Field;

    iput-object p7, p0, Lio/github/genie/originos/LauncherContract$Springs;->from:Ljava/lang/reflect/Field;

    iput-object p8, p0, Lio/github/genie/originos/LauncherContract$Springs;->to:Ljava/lang/reflect/Field;

    iput-object p9, p0, Lio/github/genie/originos/LauncherContract$Springs;->iconStart:Ljava/lang/reflect/Field;

    iput-object p10, p0, Lio/github/genie/originos/LauncherContract$Springs;->springs:Ljava/util/List;

    return-void
.end method
"""
assert "iput-object p10, p0, Lio/github/genie/originos/LauncherContract$Springs;->springs:" not in sp_src
springs_path.write_text(sp_src + springs_ctor, encoding="utf-8")

# 1d4. Support both China (com.bbk.launcher2) & Global (com.android.launcher3) in HookEntry, HomeStore, and scope array
hook_path = apk_dir / "smali/io/github/genie/originos/HookEntry.smali"
h_src = hook_path.read_text(encoding="utf-8")
hook_anchor = """    .line 18
    iget-object v1, p1, Lde/robv/android/xposed/callbacks/XC_LoadPackage$LoadPackageParam;->packageName:Ljava/lang/String;

    const-string v2, "com.bbk.launcher2"

    invoke-static {v1, v2}, Lkotlin/jvm/internal/Intrinsics;->areEqual(Ljava/lang/Object;Ljava/lang/Object;)Z

    move-result v1

    if-eqz v1, :cond_2

    iget-object v1, p1, Lde/robv/android/xposed/callbacks/XC_LoadPackage$LoadPackageParam;->processName:Ljava/lang/String;

    invoke-static {v1, v2}, Lkotlin/jvm/internal/Intrinsics;->areEqual(Ljava/lang/Object;Ljava/lang/Object;)Z

    move-result v1

    if-nez v1, :cond_0

    goto :goto_1"""
assert h_src.count(hook_anchor) == 1, "HookEntry launcher package anchor not uniquely found"
hook_patch = """    .line 18
    iget-object v1, p1, Lde/robv/android/xposed/callbacks/XC_LoadPackage$LoadPackageParam;->packageName:Ljava/lang/String;

    iget-object v2, p1, Lde/robv/android/xposed/callbacks/XC_LoadPackage$LoadPackageParam;->processName:Ljava/lang/String;

    invoke-static {v1, v2}, Lio/github/genie/originos/Os6Contract;->isSupportedLauncher(Ljava/lang/String;Ljava/lang/String;)Z

    move-result v1

    if-nez v1, :cond_0

    goto :goto_1"""
h_src = h_src.replace(hook_anchor, hook_patch, 1)

# 1d4b. Debounce XSharedPreferences.hasFileChanged(), sync live A/B engine mode, and cache active Config
prefs_anchor = """.method private static final install$lambda$0(Lde/robv/android/xposed/XSharedPreferences;)Lio/github/genie/originos/Config;
    .locals 1

    .line 33
    invoke-virtual {p0}, Lde/robv/android/xposed/XSharedPreferences;->hasFileChanged()Z

    move-result v0

    if-eqz v0, :cond_0

    invoke-virtual {p0}, Lde/robv/android/xposed/XSharedPreferences;->reload()V

    .line 34
    :cond_0
    sget-object v0, Lio/github/genie/originos/Config;->Companion:Lio/github/genie/originos/Config$Companion;

    check-cast p0, Landroid/content/SharedPreferences;

    invoke-virtual {v0, p0}, Lio/github/genie/originos/Config$Companion;->active(Landroid/content/SharedPreferences;)Lio/github/genie/originos/Config;

    move-result-object p0

    return-object p0
.end method"""
assert h_src.count(prefs_anchor) == 1, "HookEntry prefs install$lambda$0 anchor not uniquely found"
prefs_patch = """.method private static final install$lambda$0(Lde/robv/android/xposed/XSharedPreferences;)Lio/github/genie/originos/Config;
    .locals 2

    .line 33
    invoke-static {}, Lio/github/genie/originos/GeniePerf;->shouldCheckPrefs()Z

    move-result v0

    if-eqz v0, :cond_0

    invoke-virtual {p0}, Lde/robv/android/xposed/XSharedPreferences;->hasFileChanged()Z

    move-result v0

    if-eqz v0, :cond_0

    invoke-virtual {p0}, Lde/robv/android/xposed/XSharedPreferences;->reload()V

    invoke-static {}, Lio/github/genie/originos/GeniePerf;->invalidateConfigCache()V

    .line 34
    :cond_0
    check-cast p0, Landroid/content/SharedPreferences;

    invoke-static {p0}, Lio/github/genie/originos/GeniePerf;->syncFromPrefs(Landroid/content/SharedPreferences;)V

    invoke-static {p0}, Lio/github/genie/originos/GeniePerf;->getCachedConfig(Landroid/content/SharedPreferences;)Ljava/lang/Object;

    move-result-object v0

    sget-object v1, Lio/github/genie/originos/GeniePerf;->CONFIG_CACHE_MISS:Ljava/lang/Object;

    if-eq v0, v1, :cond_miss

    check-cast v0, Lio/github/genie/originos/Config;

    return-object v0

    :cond_miss
    sget-object v0, Lio/github/genie/originos/Config;->Companion:Lio/github/genie/originos/Config$Companion;

    invoke-virtual {v0, p0}, Lio/github/genie/originos/Config$Companion;->active(Landroid/content/SharedPreferences;)Lio/github/genie/originos/Config;

    move-result-object v1

    invoke-static {p0, v1}, Lio/github/genie/originos/GeniePerf;->putCachedConfig(Landroid/content/SharedPreferences;Ljava/lang/Object;)V

    return-object v1
.end method"""
hook_path.write_text(h_src.replace(prefs_anchor, prefs_patch, 1), encoding="utf-8")

hs_path = apk_dir / "smali/io/github/genie/originos/HomeStore.smali"
hs_src = hs_path.read_text(encoding="utf-8")
hs_anchor = """    invoke-virtual {p0}, Lio/github/genie/originos/HomeStore;->getCallingPackage()Ljava/lang/String;

    move-result-object p1

    const-string v0, "com.bbk.launcher2"

    invoke-static {p1, v0}, Lkotlin/jvm/internal/Intrinsics;->areEqual(Ljava/lang/Object;Ljava/lang/Object;)Z

    move-result p1"""
assert hs_src.count(hs_anchor) == 1, "HomeStore callingPackage anchor not uniquely found"
hs_patch = """    invoke-virtual {p0}, Lio/github/genie/originos/HomeStore;->getCallingPackage()Ljava/lang/String;

    move-result-object p1

    invoke-static {p1}, Lio/github/genie/originos/Os6Contract;->isLauncherPackage(Ljava/lang/String;)Z

    move-result p1"""
hs_path.write_text(hs_src.replace(hs_anchor, hs_patch, 1), encoding="utf-8")

hsc_path = apk_dir / "smali/io/github/genie/originos/HomeStore$Companion.smali"
hsc_src = hsc_path.read_text(encoding="utf-8")
hsc_anchor = """    .line 47
    new-instance p0, Landroid/content/Intent;

    const-string v0, "io.github.genie.originos.HOME"

    invoke-direct {p0, v0}, Landroid/content/Intent;-><init>(Ljava/lang/String;)V

    const-string v0, "com.bbk.launcher2"

    invoke-virtual {p0, v0}, Landroid/content/Intent;->setPackage(Ljava/lang/String;)Landroid/content/Intent;

    move-result-object p0

    invoke-virtual {p1, p0}, Landroid/content/Context;->sendBroadcast(Landroid/content/Intent;)V"""
assert hsc_src.count(hsc_anchor) == 1, "HomeStore$Companion.ask anchor not uniquely found"
hsc_patch = """    .line 47
    invoke-static {p1}, Lio/github/genie/originos/Os6Contract;->askHome(Landroid/content/Context;)V"""
hsc_path.write_text(hsc_src.replace(hsc_anchor, hsc_patch, 1), encoding="utf-8")

arrays_path = apk_dir / "res/values/arrays.xml"
arr_src = arrays_path.read_text(encoding="utf-8")
if "com.android.launcher3" not in arr_src:
    arr_anchor = "        <item>com.bbk.launcher2</item>"
    assert arr_src.count(arr_anchor) == 1, "arrays.xml scope anchor not uniquely found"
    arrays_path.write_text(
        arr_src.replace(arr_anchor, arr_anchor + "\n        <item>com.android.launcher3</item>", 1),
        encoding="utf-8",
    )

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

engine_anchor = """    .line 123
    check-cast v1, Landroid/view/View;

    invoke-virtual {v13, v1}, Landroid/widget/LinearLayout;->addView(Landroid/view/View;)V

    .line 126
    sget v1, Lio/github/genie/originos/R$string;->opening:I"""
assert s_src.count(engine_anchor) == 1, "SettingsActivity engine mode anchor not uniquely found"
engine_patch = """    .line 123
    check-cast v1, Landroid/view/View;

    invoke-virtual {v13, v1}, Landroid/widget/LinearLayout;->addView(Landroid/view/View;)V

    invoke-static {v13}, Lio/github/genie/originos/EngineModeToggle;->attach(Landroid/widget/LinearLayout;)V

    invoke-static {v13}, Lio/github/genie/originos/SplashScreenToggle;->attach(Landroid/widget/LinearLayout;)V

    .line 126
    sget v1, Lio/github/genie/originos/R$string;->opening:I"""
s_src = s_src.replace(engine_anchor, engine_patch, 1)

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

    invoke-static {p0}, Lio/github/genie/originos/SplashScreenToggle;->onStart(Landroid/app/Activity;)V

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

    invoke-static {p0}, Lio/github/genie/originos/SplashScreenToggle;->onStop(Landroid/app/Activity;)V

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

    invoke-static {p0}, Lio/github/genie/originos/SplashScreenToggle;->onDestroy(Landroid/app/Activity;)V

    invoke-super {p0}, Landroid/app/Activity;->onDestroy()V

    return-void
.end method
"""
assert ".method protected attachBaseContext(" not in s_src
assert ".method protected onDestroy(" not in s_src
s_src = s_src + extra_methods
settings_path.write_text(s_src, encoding="utf-8")

# 1g. Add INTERNET + REQUEST_INSTALL_PACKAGES permissions, launcher <queries>, and UpdateFileProvider
manifest_path = apk_dir / "AndroidManifest.xml"
mf = manifest_path.read_text(encoding="utf-8")
if 'android:name="com.android.launcher3"' not in mf:
    assert "</queries>" in mf
    mf = mf.replace(
        "    </queries>",
        '        <package android:name="com.bbk.launcher2"/>\n'
        '        <package android:name="com.android.launcher3"/>\n'
        '    </queries>',
        1,
    )
perms = ""
if "android.permission.INTERNET" not in mf:
    perms += '<uses-permission android:name="android.permission.INTERNET"/>\n    '
if "android.permission.REQUEST_INSTALL_PACKAGES" not in mf:
    perms += '<uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES"/>\n    '
if perms:
    assert "<application " in mf
    mf = mf.replace("<application ", perms + "<application ", 1)
if "io.github.genie.originos.UpdateFileProvider" not in mf:
    assert "</application>" in mf
    provider_xml = (
        '        <provider android:authorities="io.github.genie.originos.updateprovider" '
        'android:exported="false" android:grantUriPermissions="true" '
        'android:name="io.github.genie.originos.UpdateFileProvider"/>\n'
        '    </application>'
    )
    mf = mf.replace("    </application>", provider_xml, 1)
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

    invoke-static {p1}, Lio/github/genie/originos/SplashScreenToggle;->registerReceiver(Landroid/content/Context;)V

    invoke-static {p1}, Lio/github/genie/originos/GeniePerf;->init(Landroid/content/Context;)V

    return-void"""
hp_path.write_text(hp_src.replace(hp_anchor, hp_patch, 1), encoding="utf-8")

# 1h. Performance & stability patches (v1.8.2 — zero visual loss)

# 1h-1. Factorized, scanline-adaptive AGSL warp shader in Sheet, GenieSession, and Preview
OLD_SHADER = (
    r'"\n            uniform shader page;\n'
    r'            uniform float2 size;\n'
    r'            uniform float2 span;\n'
    r'            uniform float4 left;\n'
    r'            uniform float4 right;\n'
    r'            uniform float squeeze;\n'
    r'            uniform float hanging;\n'
    r'            float edge(float4 e, float q) { return e.x + q * (e.y + q * (e.z + q * e.w)); }\n'
    r'            half4 at(float2 p) {\n'
    r'                float q = clamp((p.y - span.x) / (span.y - span.x), 0.0, 1.0);\n'
    r'                float l = edge(left, q);\n'
    r'                float u = clamp((p.x - l) / max(edge(right, q) - l, 1.0), 0.0, 1.0);\n'
    r'                float t = mix(q, 1.0 - q, hanging);\n'
    r'                float b = 1.0 + squeeze;\n'
    r'                float v = 2.0 * t / (b + sqrt(max(b * b - 4.0 * squeeze * t, 0.0)));\n'
    r'                return page.eval(float2(u, mix(v, 1.0 - v, hanging)) * size);\n'
    r'            }\n'
    r'            half4 main(float2 p) {\n'
    r'                half4 sum = half4(0.0);\n'
    r'                for (int i = 0; i < 4; i++) {\n'
    r'                    float y = p.y - 0.375 + 0.25 * float(i);\n'
    r'                    sum += at(float2(p.x - 0.25, y)) + at(float2(p.x + 0.25, y));\n'
    r'                }\n'
    r'                return sum * 0.125;\n'
    r'            }\n'
    r'        "'
)
NEW_SHADER = (
    r'"\n            uniform shader page;\n'
    r'            uniform float2 size;\n'
    r'            uniform float2 span;\n'
    r'            uniform float4 left;\n'
    r'            uniform float4 right;\n'
    r'            uniform float squeeze;\n'
    r'            uniform float hanging;\n'
    r'            float edge(float4 e, float q) { return e.x + q * (e.y + q * (e.z + q * e.w)); }\n'
    r'            half4 row2(float px, float py, float invSpan, float b, float bb, float s4) {\n'
    r'                float q = clamp((py - span.x) * invSpan, 0.0, 1.0);\n'
    r'                float l = edge(left, q);\n'
    r'                float invW = 1.0 / max(edge(right, q) - l, 1.0);\n'
    r'                float t = mix(q, 1.0 - q, hanging);\n'
    r'                float v = 2.0 * t / max(b + sqrt(max(bb - s4 * t, 0.0)), 0.0001);\n'
    r'                float vy = mix(v, 1.0 - v, hanging) * size.y;\n'
    r'                float u1 = clamp((px - 0.25 - l) * invW, 0.0, 1.0) * size.x;\n'
    r'                float u2 = clamp((px + 0.25 - l) * invW, 0.0, 1.0) * size.x;\n'
    r'                return page.eval(float2(u1, vy)) + page.eval(float2(u2, vy));\n'
    r'            }\n'
    r'            half4 main(float2 p) {\n'
    r'                float invSpan = 1.0 / max(span.y - span.x, 1.0);\n'
    r'                float b = 1.0 + squeeze;\n'
    r'                float bb = b * b;\n'
    r'                float s4 = 4.0 * squeeze;\n'
    r'                float q0 = clamp((p.y - span.x) * invSpan, 0.0, 1.0);\n'
    r'                float l0 = edge(left, q0);\n'
    r'                float w0 = max(edge(right, q0) - l0, 1.0);\n'
    r'                float t0 = mix(q0, 1.0 - q0, hanging);\n'
    r'                float d0 = sqrt(max(bb - s4 * t0, 0.0));\n'
    r'                float rate = max(size.x / w0, (size.y * invSpan) / max(d0, 0.25));\n'
    r'                if (rate < 1.85) {\n'
    r'                    float u0 = clamp((p.x - l0) / w0, 0.0, 1.0) * size.x;\n'
    r'                    float v0 = 2.0 * t0 / max(b + d0, 0.0001);\n'
    r'                    return page.eval(float2(u0, mix(v0, 1.0 - v0, hanging) * size.y));\n'
    r'                }\n'
    r'                return (row2(p.x, p.y - 0.25, invSpan, b, bb, s4) + row2(p.x, p.y + 0.25, invSpan, b, bb, s4)) * 0.25;\n'
    r'            }\n'
    r'        "'
)

for shader_file in ("Sheet.smali", "Preview.smali"):
    sp = apk_dir / "smali/io/github/genie/originos" / shader_file
    stxt = sp.read_text(encoding="utf-8")
    assert stxt.count(OLD_SHADER) == 1, f"AGSL shader literal not uniquely found in {shader_file}"
    sp.write_text(stxt.replace(OLD_SHADER, NEW_SHADER, 1), encoding="utf-8")

# GenieSession.smali borrows a pooled Analytic RuntimeShader (or creates Original 1.8 shader)
# via GeniePerf.borrowPageShader() so the Launcher Main Thread skips SkSL parsing on app tap.
gs_shader_path = apk_dir / "smali/io/github/genie/originos/GenieSession.smali"
gs_shader_src = gs_shader_path.read_text(encoding="utf-8")
gs_shader_old = (
    "    new-instance p1, Landroid/graphics/RuntimeShader;\n\n"
    f"    const-string p2, {OLD_SHADER}\n\n"
    "    invoke-direct {p1, p2}, Landroid/graphics/RuntimeShader;-><init>(Ljava/lang/String;)V"
)
gs_shader_new = (
    "    invoke-static {}, Lio/github/genie/originos/GeniePerf;->borrowPageShader()Landroid/graphics/RuntimeShader;\n\n"
    "    move-result-object p1"
)
assert gs_shader_src.count(gs_shader_old) == 1, "GenieSession RuntimeShader init anchor not uniquely found"
gs_shader_path.write_text(gs_shader_src.replace(gs_shader_old, gs_shader_new, 1), encoding="utf-8")

# 1h-2. FramePool.smali: live A/B pool retention (15s/3-slot vs 5s/5-slot), GPU in-flight cap (2 vs 5),
#       and safe presenter-thread fence await with ADPF GPU timing feedback
fp_path = apk_dir / "smali/io/github/genie/originos/FramePool.smali"
fp_src = fp_path.read_text(encoding="utf-8")

assert fp_src.count("const-wide/16 v2, 0x1388") == 1
fp_src = fp_src.replace(
    "const-wide/16 v2, 0x1388",
    "invoke-static {}, Lio/github/genie/originos/GeniePerf;->poolKeepMs()J\n\n    move-result-wide v2",
    1,
)
assert fp_src.count("const-wide/16 v2, 0x13ec") == 1
fp_src = fp_src.replace(
    "const-wide/16 v2, 0x13ec",
    "invoke-static {}, Lio/github/genie/originos/GeniePerf;->poolTidyDelayMs()J\n\n    move-result-wide v2",
    1,
)

spare_cap_old = """    sget-object v2, Lio/github/genie/originos/FramePool;->spare:Ljava/util/ArrayList;

    invoke-virtual {v2}, Ljava/util/ArrayList;->size()I

    move-result v3

    const/4 v4, 0x5

    if-ge v3, v4, :cond_2"""
spare_cap_new = spare_cap_old.replace(
    "const/4 v4, 0x5",
    "invoke-static {}, Lio/github/genie/originos/GeniePerf;->poolMaxSpare()I\n\n    move-result v4",
    1,
)
assert fp_src.count(spare_cap_old) == 1, "FramePool.finish spare cap anchor not uniquely found"
fp_src = fp_src.replace(spare_cap_old, spare_cap_new, 1)

fp_bp_old = """    .line 72
    :cond_0
    iget-object v0, p0, Lio/github/genie/originos/FramePool;->slots:Ljava/util/ArrayList;

    check-cast v0, Ljava/lang/Iterable;

    .line 157
    invoke-interface {v0}, Ljava/lang/Iterable;->iterator()Ljava/util/Iterator;

    move-result-object v0

    :cond_1
    invoke-interface {v0}, Ljava/util/Iterator;->hasNext()Z

    move-result v2

    if-eqz v2, :cond_2

    invoke-interface {v0}, Ljava/util/Iterator;->next()Ljava/lang/Object;

    move-result-object v2

    move-object v3, v2

    check-cast v3, Lio/github/genie/originos/FramePool$Slot;

    .line 72
    invoke-virtual {v3}, Lio/github/genie/originos/FramePool$Slot;->free()Z

    move-result v3

    if-eqz v3, :cond_1

    goto :goto_0

    :cond_2
    const/4 v2, 0x0

    :goto_0
    check-cast v2, Lio/github/genie/originos/FramePool$Slot;"""
fp_bp_new = """    .line 72
    :cond_0
    iget-object v0, p0, Lio/github/genie/originos/FramePool;->slots:Ljava/util/ArrayList;

    invoke-virtual {v0}, Ljava/util/ArrayList;->size()I

    move-result v4

    const/4 v5, 0x0

    const/4 v6, 0x0

    const/4 v2, 0x0

    :bp_loop
    if-ge v5, v4, :bp_done

    invoke-virtual {v0, v5}, Ljava/util/ArrayList;->get(I)Ljava/lang/Object;

    move-result-object v3

    check-cast v3, Lio/github/genie/originos/FramePool$Slot;

    invoke-virtual {v3}, Lio/github/genie/originos/FramePool$Slot;->getDrawing()Z

    move-result v7

    if-eqz v7, :bp_not_drawing

    add-int/lit8 v6, v6, 0x1

    invoke-static {}, Lio/github/genie/originos/GeniePerf;->maxInFlightFrames()I

    move-result v7

    if-lt v6, v7, :bp_next

    return v1

    :bp_not_drawing
    if-nez v2, :bp_next

    invoke-virtual {v3}, Lio/github/genie/originos/FramePool$Slot;->free()Z

    move-result v7

    if-eqz v7, :bp_next

    move-object v2, v3

    :bp_next
    add-int/lit8 v5, v5, 0x1

    goto :bp_loop

    :bp_done"""
assert fp_src.count(fp_bp_old) == 1, "FramePool.draw backpressure anchor not uniquely found"
fp_src = fp_src.replace(fp_bp_old, fp_bp_new, 1)

fp_draw_old = re.compile(
    r"\.method private static final draw\$lambda\$1\("
    r"Lio/github/genie/originos/FramePool;"
    r"Lkotlin/jvm/functions/Function1;"
    r"Lio/github/genie/originos/FramePool\$Slot;"
    r"JLandroid/graphics/HardwareBufferRenderer\$RenderResult;\)V"
    r"[\s\S]*?^\.end method$",
    flags=re.MULTILINE,
)
fp_draw_new = """.method private static final draw$lambda$1(Lio/github/genie/originos/FramePool;Lkotlin/jvm/functions/Function1;Lio/github/genie/originos/FramePool$Slot;JLandroid/graphics/HardwareBufferRenderer$RenderResult;)V
    .locals 7

    invoke-static {}, Lio/github/genie/originos/GeniePerf;->acquirePresenterTx()Landroid/view/SurfaceControl$Transaction;

    move-result-object v0

    invoke-virtual {p5}, Landroid/graphics/HardwareBufferRenderer$RenderResult;->getFence()Landroid/hardware/SyncFence;

    move-result-object v1

    const/4 v6, 0x0

    :try_start_0
    invoke-virtual {p5}, Landroid/graphics/HardwareBufferRenderer$RenderResult;->getStatus()I

    move-result v2

    if-nez v2, :cond_0

    sget-object v2, Lio/github/genie/originos/FramePool;->PATIENCE:Ljava/time/Duration;

    invoke-static {v1, v2}, Lio/github/genie/originos/GeniePerf;->awaitFence(Landroid/hardware/SyncFence;Ljava/time/Duration;)Z

    move-result v2

    if-eqz v2, :cond_0

    invoke-static {p2}, Lio/github/genie/originos/GeniePerf;->reportGpuFrameDone(Ljava/lang/Object;)V

    iget-boolean v2, p0, Lio/github/genie/originos/FramePool;->closed:Z

    if-nez v2, :cond_0

    invoke-interface {p1, v0}, Lkotlin/jvm/functions/Function1;->invoke(Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object v2

    check-cast v2, Ljava/lang/Boolean;

    invoke-virtual {v2}, Ljava/lang/Boolean;->booleanValue()Z

    move-result v2

    if-eqz v2, :cond_0

    const/4 v2, 0x1

    invoke-virtual {p2, v2}, Lio/github/genie/originos/FramePool$Slot;->setShown(Z)V

    const-wide/16 v4, 0x0

    cmp-long v2, p3, v4

    if-ltz v2, :cond_skip_tl

    invoke-virtual {v0, p3, p4}, Landroid/view/SurfaceControl$Transaction;->setFrameTimeline(J)Landroid/view/SurfaceControl$Transaction;

    :cond_skip_tl
    iget-object v2, p0, Lio/github/genie/originos/FramePool;->target:Landroid/view/SurfaceControl;

    invoke-virtual {p2}, Lio/github/genie/originos/FramePool$Slot;->getBuffer()Landroid/hardware/HardwareBuffer;

    move-result-object v3

    new-instance v4, Lio/github/genie/originos/FramePool$$ExternalSyntheticLambda4;

    invoke-direct {v4, p0, p2}, Lio/github/genie/originos/FramePool$$ExternalSyntheticLambda4;-><init>(Lio/github/genie/originos/FramePool;Lio/github/genie/originos/FramePool$Slot;)V

    invoke-static {v0, v2, v3, v4, p2}, Lio/github/genie/originos/GeniePerf;->presentBuffer(Landroid/view/SurfaceControl$Transaction;Landroid/view/SurfaceControl;Landroid/hardware/HardwareBuffer;Ljava/util/function/Consumer;Ljava/lang/Object;)Z

    move-result v6
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    :cond_0
    invoke-static {v1}, Lio/github/genie/originos/GeniePerf;->closeQuietly(Landroid/hardware/SyncFence;)V

    invoke-static {v0, v6}, Lio/github/genie/originos/GeniePerf;->releasePresenterTx(Landroid/view/SurfaceControl$Transaction;Z)V

    const/4 v2, 0x0

    invoke-virtual {p2, v2}, Lio/github/genie/originos/FramePool$Slot;->setDrawing(Z)V

    iget-boolean v2, p0, Lio/github/genie/originos/FramePool;->closed:Z

    if-eqz v2, :cond_ret

    iget-object v2, p0, Lio/github/genie/originos/FramePool;->handler:Landroid/os/Handler;

    new-instance v3, Lio/github/genie/originos/FramePool$$ExternalSyntheticLambda5;

    invoke-direct {v3, p2, p0}, Lio/github/genie/originos/FramePool$$ExternalSyntheticLambda5;-><init>(Lio/github/genie/originos/FramePool$Slot;Lio/github/genie/originos/FramePool;)V

    invoke-virtual {v2, v3}, Landroid/os/Handler;->post(Ljava/lang/Runnable;)Z

    :cond_ret
    return-void

    :catchall_0
    move-exception v2

    invoke-static {v1}, Lio/github/genie/originos/GeniePerf;->closeQuietly(Landroid/hardware/SyncFence;)V

    const/4 v3, 0x0

    invoke-static {v0, v3}, Lio/github/genie/originos/GeniePerf;->releasePresenterTx(Landroid/view/SurfaceControl$Transaction;Z)V

    invoke-virtual {p2, v3}, Lio/github/genie/originos/FramePool$Slot;->setDrawing(Z)V

    iget-boolean v3, p0, Lio/github/genie/originos/FramePool;->closed:Z

    if-eqz v3, :cond_rethrow

    iget-object v3, p0, Lio/github/genie/originos/FramePool;->handler:Landroid/os/Handler;

    new-instance v4, Lio/github/genie/originos/FramePool$$ExternalSyntheticLambda5;

    invoke-direct {v4, p2, p0}, Lio/github/genie/originos/FramePool$$ExternalSyntheticLambda5;-><init>(Lio/github/genie/originos/FramePool$Slot;Lio/github/genie/originos/FramePool;)V

    invoke-virtual {v3, v4}, Landroid/os/Handler;->post(Ljava/lang/Runnable;)Z

    :cond_rethrow
    throw v2
.end method"""
fp_src, fp_n = fp_draw_old.subn(fp_draw_new, fp_src)
assert fp_n == 1, f"Expected 1 FramePool.draw$lambda$1 replacement, got {fp_n}"

fp_rec_old = """    :try_start_0
    sget-object v2, Landroid/graphics/PorterDuff$Mode;->CLEAR:Landroid/graphics/PorterDuff$Mode;

    invoke-virtual {v0, v1, v2}, Landroid/graphics/RecordingCanvas;->drawColor(ILandroid/graphics/PorterDuff$Mode;)V

    .line 78
    invoke-interface {p1, v0}, Lkotlin/jvm/functions/Function1;->invoke(Ljava/lang/Object;)Ljava/lang/Object;
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    .line 80
    invoke-virtual {v7}, Lio/github/genie/originos/FramePool$Slot;->getNode()Landroid/graphics/RenderNode;

    move-result-object p1

    invoke-virtual {p1}, Landroid/graphics/RenderNode;->endRecording()V

    const/4 p1, 0x1

    .line 82
    invoke-virtual {v7, p1}, Lio/github/genie/originos/FramePool$Slot;->setDrawing(Z)V

    .line 83
    invoke-virtual {v7}, Lio/github/genie/originos/FramePool$Slot;->getRenderer()Landroid/graphics/HardwareBufferRenderer;

    move-result-object v0

    invoke-virtual {v0}, Landroid/graphics/HardwareBufferRenderer;->obtainRenderRequest()Landroid/graphics/HardwareBufferRenderer$RenderRequest;

    move-result-object v0

    iget-object v1, p0, Lio/github/genie/originos/FramePool;->presenter:Landroid/os/Handler;

    new-instance v2, Lio/github/genie/originos/FramePool$$ExternalSyntheticLambda0;

    invoke-direct {v2, v1}, Lio/github/genie/originos/FramePool$$ExternalSyntheticLambda0;-><init>(Landroid/os/Handler;)V

    new-instance v4, Lio/github/genie/originos/FramePool$$ExternalSyntheticLambda1;

    move-object v5, p0

    move-wide v8, p2

    move-object v6, p4

    invoke-direct/range {v4 .. v9}, Lio/github/genie/originos/FramePool$$ExternalSyntheticLambda1;-><init>(Lio/github/genie/originos/FramePool;Lkotlin/jvm/functions/Function1;Lio/github/genie/originos/FramePool$Slot;J)V

    invoke-virtual {v0, v2, v4}, Landroid/graphics/HardwareBufferRenderer$RenderRequest;->draw(Ljava/util/concurrent/Executor;Ljava/util/function/Consumer;)V

    return p1

    :catchall_0
    move-exception v0

    move-object p0, v0

    .line 80
    invoke-virtual {v7}, Lio/github/genie/originos/FramePool$Slot;->getNode()Landroid/graphics/RenderNode;"""
fp_rec_new = """    invoke-static {v7}, Lio/github/genie/originos/GeniePerf;->beginSlotRecord(Ljava/lang/Object;)V

    :try_start_0
    sget-object v2, Landroid/graphics/PorterDuff$Mode;->CLEAR:Landroid/graphics/PorterDuff$Mode;

    invoke-virtual {v0, v1, v2}, Landroid/graphics/RecordingCanvas;->drawColor(ILandroid/graphics/PorterDuff$Mode;)V

    .line 78
    invoke-interface {p1, v0}, Lkotlin/jvm/functions/Function1;->invoke(Ljava/lang/Object;)Ljava/lang/Object;
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    invoke-static {}, Lio/github/genie/originos/GeniePerf;->endSlotRecord()V

    .line 80
    invoke-virtual {v7}, Lio/github/genie/originos/FramePool$Slot;->getNode()Landroid/graphics/RenderNode;

    move-result-object p1

    invoke-virtual {p1}, Landroid/graphics/RenderNode;->endRecording()V

    const/4 p1, 0x1

    .line 82
    invoke-virtual {v7, p1}, Lio/github/genie/originos/FramePool$Slot;->setDrawing(Z)V

    invoke-static {v7}, Lio/github/genie/originos/GeniePerf;->markFrameSubmit(Ljava/lang/Object;)V

    .line 83
    invoke-virtual {v7}, Lio/github/genie/originos/FramePool$Slot;->getRenderer()Landroid/graphics/HardwareBufferRenderer;

    move-result-object v0

    invoke-virtual {v0}, Landroid/graphics/HardwareBufferRenderer;->obtainRenderRequest()Landroid/graphics/HardwareBufferRenderer$RenderRequest;

    move-result-object v0

    iget-object v1, p0, Lio/github/genie/originos/FramePool;->presenter:Landroid/os/Handler;

    invoke-static {v1}, Lio/github/genie/originos/GeniePerf;->executorFor(Landroid/os/Handler;)Ljava/util/concurrent/Executor;

    move-result-object v2

    new-instance v4, Lio/github/genie/originos/FramePool$$ExternalSyntheticLambda1;

    move-object v5, p0

    move-wide v8, p2

    move-object v6, p4

    invoke-direct/range {v4 .. v9}, Lio/github/genie/originos/FramePool$$ExternalSyntheticLambda1;-><init>(Lio/github/genie/originos/FramePool;Lkotlin/jvm/functions/Function1;Lio/github/genie/originos/FramePool$Slot;J)V

    invoke-virtual {v0, v2, v4}, Landroid/graphics/HardwareBufferRenderer$RenderRequest;->draw(Ljava/util/concurrent/Executor;Ljava/util/function/Consumer;)V

    return p1

    :catchall_0
    move-exception v0

    move-object p0, v0

    invoke-static {}, Lio/github/genie/originos/GeniePerf;->endSlotRecord()V

    .line 80
    invoke-virtual {v7}, Lio/github/genie/originos/FramePool$Slot;->getNode()Landroid/graphics/RenderNode;"""
assert fp_src.count(fp_rec_old) == 1, "FramePool.draw record/submit anchor not uniquely found"
fp_src = fp_src.replace(fp_rec_old, fp_rec_new, 1)

fp_rel_old = """    .line 112
    invoke-virtual {p2}, Landroid/hardware/SyncFence;->isValid()Z

    move-result p2

    if-nez p2, :cond_0

    invoke-static {}, Landroid/os/SystemClock;->uptimeMillis()J

    move-result-wide v0

    const-wide/16 v2, 0x28"""
fp_rel_new = """    .line 112
    invoke-static {p2}, Lio/github/genie/originos/GeniePerf;->noteReleaseFence(Landroid/hardware/SyncFence;)V

    invoke-virtual {p2}, Landroid/hardware/SyncFence;->isValid()Z

    move-result p2

    if-nez p2, :cond_0

    invoke-static {}, Landroid/os/SystemClock;->uptimeMillis()J

    move-result-wide v0

    invoke-static {}, Lio/github/genie/originos/GeniePerf;->invalidFenceRestMs()J

    move-result-wide v2"""
assert fp_src.count(fp_rel_old) == 1, "FramePool.released anchor not uniquely found"
fp_src = fp_src.replace(fp_rel_old, fp_rel_new, 1)

fp_max_old = """    .line 73
    :cond_4
    iget-object v0, p0, Lio/github/genie/originos/FramePool;->slots:Ljava/util/ArrayList;

    invoke-virtual {v0}, Ljava/util/ArrayList;->size()I

    move-result v0

    const/4 v2, 0x5

    if-ge v0, v2, :cond_5"""
fp_max_new = """    .line 73
    :cond_4
    iget-object v0, p0, Lio/github/genie/originos/FramePool;->slots:Ljava/util/ArrayList;

    invoke-virtual {v0}, Ljava/util/ArrayList;->size()I

    move-result v0

    invoke-static {}, Lio/github/genie/originos/GeniePerf;->maxPoolSlots()I

    move-result v2

    if-ge v0, v2, :cond_5"""
assert fp_src.count(fp_max_old) == 1, "FramePool.draw maxPoolSlots anchor not uniquely found"
fp_src = fp_src.replace(fp_max_old, fp_max_new, 1)

fp_tidy_old = """.method private final tidy()V
    .locals 4

    .line 135
    invoke-static {}, Landroid/os/SystemClock;->uptimeMillis()J"""
fp_tidy_new = """.method private final tidy()V
    .locals 4

    invoke-static {}, Lio/github/genie/originos/GeniePerf;->isAnimating()Z

    move-result v0

    if-eqz v0, :cond_not_anim

    return-void

    :cond_not_anim
    .line 135
    invoke-static {}, Landroid/os/SystemClock;->uptimeMillis()J"""
assert fp_src.count(fp_tidy_old) == 1, "FramePool.tidy anchor not uniquely found"
fp_src = fp_src.replace(fp_tidy_old, fp_tidy_new, 1)
fp_path.write_text(fp_src, encoding="utf-8")

# 1h-2a. FramePool$Slot.smali: defer synchronous CanvasContext teardown while any animation is active
fps_path = apk_dir / "smali/io/github/genie/originos/FramePool$Slot.smali"
fps_src = fps_path.read_text(encoding="utf-8")
fps_close_old = """.method public final close()V
    .locals 1

    .line 53
    iget-object v0, p0, Lio/github/genie/originos/FramePool$Slot;->released:Landroid/hardware/SyncFence;"""
fps_close_new = """.method public final close()V
    .locals 1

    invoke-static {p0}, Lio/github/genie/originos/GeniePerf;->deferSlotCloseIfBusy(Lio/github/genie/originos/FramePool$Slot;)Z

    move-result v0

    if-eqz v0, :cond_now

    return-void

    :cond_now
    invoke-virtual {p0}, Lio/github/genie/originos/FramePool$Slot;->closeNow$genie()V

    return-void
.end method

.method public final closeNow$genie()V
    .locals 1

    invoke-static {p0}, Lio/github/genie/originos/GeniePerf;->forgetSlot(Ljava/lang/Object;)V

    .line 53
    iget-object v0, p0, Lio/github/genie/originos/FramePool$Slot;->released:Landroid/hardware/SyncFence;"""
assert fps_src.count(fps_close_old) == 1, "FramePool$Slot.close anchor not uniquely found"
fps_path.write_text(fps_src.replace(fps_close_old, fps_close_new, 1), encoding="utf-8")

# 1h-2b. FlyingIcon.smali: deterministic copy cleanup, linear filter & single-pass shader helpers
fi_path = apk_dir / "smali/io/github/genie/originos/FlyingIcon.smali"
fi_src = fi_path.read_text(encoding="utf-8")
fi_copy_old = """    invoke-virtual {p1}, Landroid/graphics/Bitmap;->getConfig()Landroid/graphics/Bitmap$Config;

    move-result-object v0

    sget-object v1, Landroid/graphics/Bitmap$Config;->HARDWARE:Landroid/graphics/Bitmap$Config;

    if-ne v0, v1, :cond_1

    sget-object v0, Landroid/graphics/Bitmap$Config;->ARGB_8888:Landroid/graphics/Bitmap$Config;

    invoke-virtual {p1, v0, v2}, Landroid/graphics/Bitmap;->copy(Landroid/graphics/Bitmap$Config;Z)Landroid/graphics/Bitmap;

    move-result-object p1

    .line 30
    :cond_1
    new-instance v0, Landroid/graphics/Canvas;

    invoke-direct {v0, p2}, Landroid/graphics/Canvas;-><init>(Landroid/graphics/Bitmap;)V

    new-instance v1, Landroid/graphics/Rect;

    invoke-virtual {p2}, Landroid/graphics/Bitmap;->getWidth()I

    move-result v3

    invoke-virtual {p2}, Landroid/graphics/Bitmap;->getHeight()I

    move-result v4

    invoke-direct {v1, v2, v2, v3, v4}, Landroid/graphics/Rect;-><init>(IIII)V

    const/4 v3, 0x0

    invoke-virtual {v0, p1, p3, v1, v3}, Landroid/graphics/Canvas;->drawBitmap(Landroid/graphics/Bitmap;Landroid/graphics/Rect;Landroid/graphics/Rect;Landroid/graphics/Paint;)V"""
fi_copy_new = """    invoke-static {p2, p1, p3}, Lio/github/genie/originos/GeniePerf;->drawBitmapClean(Landroid/graphics/Bitmap;Landroid/graphics/Bitmap;Landroid/graphics/Rect;)V"""
assert fi_src.count(fi_copy_old) == 1, "FlyingIcon HARDWARE copy anchor not uniquely found"
fi_src = fi_src.replace(fi_copy_old, fi_copy_new, 1)

fi_shader_old = """    iput-object p1, p0, Lio/github/genie/originos/FlyingIcon;->shader:Landroid/graphics/BitmapShader;"""
fi_shader_new = """    invoke-static {p1}, Lio/github/genie/originos/GeniePerf;->setLinearFilter(Landroid/graphics/BitmapShader;)V

    iput-object p1, p0, Lio/github/genie/originos/FlyingIcon;->shader:Landroid/graphics/BitmapShader;"""
assert fi_src.count(fi_shader_old) == 1, "FlyingIcon shader init anchor not uniquely found"
fi_src = fi_src.replace(fi_shader_old, fi_shader_new, 1)

fi_helpers = """

.method public final getBackground$genie()I
    .locals 1

    iget v0, p0, Lio/github/genie/originos/FlyingIcon;->background:I

    return v0
.end method

.method public final prepareShader$genie(FFF)Landroid/graphics/BitmapShader;
    .locals 3

    iget-object v0, p0, Lio/github/genie/originos/FlyingIcon;->picture:Landroid/graphics/Bitmap;

    invoke-virtual {v0}, Landroid/graphics/Bitmap;->getWidth()I

    move-result v0

    int-to-float v0, v0

    div-float v0, p3, v0

    iget-object v1, p0, Lio/github/genie/originos/FlyingIcon;->placement:Landroid/graphics/Matrix;

    invoke-virtual {v1, v0, v0}, Landroid/graphics/Matrix;->setScale(FF)V

    const/high16 v2, 0x3f000000    # 0.5f

    mul-float/2addr p3, v2

    sub-float/2addr p1, p3

    iget-object p3, p0, Lio/github/genie/originos/FlyingIcon;->picture:Landroid/graphics/Bitmap;

    invoke-virtual {p3}, Landroid/graphics/Bitmap;->getHeight()I

    move-result p3

    int-to-float p3, p3

    mul-float/2addr p3, v0

    mul-float/2addr p3, v2

    sub-float/2addr p2, p3

    invoke-virtual {v1, p1, p2}, Landroid/graphics/Matrix;->postTranslate(FF)Z

    iget-object p1, p0, Lio/github/genie/originos/FlyingIcon;->shader:Landroid/graphics/BitmapShader;

    invoke-virtual {p1, v1}, Landroid/graphics/BitmapShader;->setLocalMatrix(Landroid/graphics/Matrix;)V

    return-object p1
.end method
"""
fi_path.write_text(fi_src + fi_helpers, encoding="utf-8")

# 1h-2c. GenieController.smali: zero-reflection MethodHandle getProgress() invoker
gc_path = apk_dir / "smali/io/github/genie/originos/GenieController.smali"
gc_src = gc_path.read_text(encoding="utf-8")
gc_prog_old = """.method private static final _init_$lambda$1(Lio/github/genie/originos/LauncherContract;I)F
    .locals 1

    .line 13
    invoke-virtual {p0}, Lio/github/genie/originos/LauncherContract;->getProgress()Ljava/lang/reflect/Method;

    move-result-object p0

    invoke-static {p1}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;

    move-result-object p1

    filled-new-array {p1}, [Ljava/lang/Object;

    move-result-object p1

    const/4 v0, 0x0

    invoke-virtual {p0, v0, p1}, Ljava/lang/reflect/Method;->invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object p0

    const-string p1, "null cannot be cast to non-null type kotlin.Float"

    invoke-static {p0, p1}, Lkotlin/jvm/internal/Intrinsics;->checkNotNull(Ljava/lang/Object;Ljava/lang/String;)V

    check-cast p0, Ljava/lang/Float;

    invoke-virtual {p0}, Ljava/lang/Float;->floatValue()F

    move-result p0

    return p0
.end method"""
gc_prog_new = """.method private static final _init_$lambda$1(Lio/github/genie/originos/LauncherContract;I)F
    .locals 1

    .line 13
    invoke-virtual {p0}, Lio/github/genie/originos/LauncherContract;->getProgress()Ljava/lang/reflect/Method;

    move-result-object p0

    invoke-static {p0, p1}, Lio/github/genie/originos/GeniePerf;->invokeProgress(Ljava/lang/reflect/Method;I)F

    move-result p0

    return p0
.end method"""
assert gc_src.count(gc_prog_old) == 1, "GenieController._init_$lambda$1 progress anchor not uniquely found"
gc_path.write_text(gc_src.replace(gc_prog_old, gc_prog_new, 1), encoding="utf-8")

# 1h-2d. WindowMotion.smali: zero-alloc advance() (unroll Channel[4] array allocation per VSync)
wm_path = apk_dir / "smali/io/github/genie/originos/WindowMotion.smali"
wm_src = wm_path.read_text(encoding="utf-8")
wm_adv_old = """    const/4 v3, 0x4

    .line 169
    new-array v4, v3, [Lio/github/genie/originos/WindowMotion$Channel;

    iget-object v7, v0, Lio/github/genie/originos/WindowMotion;->x:Lio/github/genie/originos/WindowMotion$Channel;

    aput-object v7, v4, v6

    iget-object v7, v0, Lio/github/genie/originos/WindowMotion;->y:Lio/github/genie/originos/WindowMotion$Channel;

    aput-object v7, v4, v5

    const/4 v5, 0x2

    iget-object v7, v0, Lio/github/genie/originos/WindowMotion;->w:Lio/github/genie/originos/WindowMotion$Channel;

    aput-object v7, v4, v5

    const/4 v5, 0x3

    iget-object v7, v0, Lio/github/genie/originos/WindowMotion;->crop:Lio/github/genie/originos/WindowMotion$Channel;

    aput-object v7, v4, v5

    :goto_3
    if-ge v6, v3, :cond_5

    aget-object v5, v4, v6

    invoke-virtual {v5, v1, v2}, Lio/github/genie/originos/WindowMotion$Channel;->advance(D)V

    add-int/lit8 v6, v6, 0x1

    goto :goto_3

    .line 170
    :cond_5"""
wm_adv_new = """    .line 169
    iget-object v3, v0, Lio/github/genie/originos/WindowMotion;->x:Lio/github/genie/originos/WindowMotion$Channel;

    invoke-virtual {v3, v1, v2}, Lio/github/genie/originos/WindowMotion$Channel;->advance(D)V

    iget-object v3, v0, Lio/github/genie/originos/WindowMotion;->y:Lio/github/genie/originos/WindowMotion$Channel;

    invoke-virtual {v3, v1, v2}, Lio/github/genie/originos/WindowMotion$Channel;->advance(D)V

    iget-object v3, v0, Lio/github/genie/originos/WindowMotion;->w:Lio/github/genie/originos/WindowMotion$Channel;

    invoke-virtual {v3, v1, v2}, Lio/github/genie/originos/WindowMotion$Channel;->advance(D)V

    iget-object v3, v0, Lio/github/genie/originos/WindowMotion;->crop:Lio/github/genie/originos/WindowMotion$Channel;

    invoke-virtual {v3, v1, v2}, Lio/github/genie/originos/WindowMotion$Channel;->advance(D)V

    .line 170"""
assert wm_src.count(wm_adv_old) == 1, "WindowMotion.advance Channel[4] anchor not uniquely found"
wm_path.write_text(wm_src.replace(wm_adv_old, wm_adv_new, 1), encoding="utf-8")

# 1h-3. LayerCapture.smali: zero-leak hasContent() + immediate recycle of rejected captures
lc2_path = apk_dir / "smali/io/github/genie/originos/LayerCapture.smali"
lc2_src = lc2_path.read_text(encoding="utf-8")

has_content_old = re.compile(
    r"\.method private final hasContent\(Landroid/graphics/Bitmap;\)Z[\s\S]*?^\.end method$",
    flags=re.MULTILINE,
)
has_content_new = """.method private final hasContent(Landroid/graphics/Bitmap;)Z
    .locals 0

    invoke-static {p1}, Lio/github/genie/originos/GeniePerf;->hasContent(Landroid/graphics/Bitmap;)Z

    move-result p0

    return p0
.end method"""
lc2_src, hc_n = has_content_old.subn(has_content_new, lc2_src)
assert hc_n == 1, f"Expected 1 LayerCapture.hasContent replacement, got {hc_n}"

lc2_asbmp_old = """    .line 33
    iget-object p2, p0, Lio/github/genie/originos/LayerCapture;->asBitmap:Ljava/lang/reflect/Method;

    new-array p3, v2, [Ljava/lang/Object;

    invoke-virtual {p2, p1, p3}, Ljava/lang/reflect/Method;->invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object p1

    instance-of p2, p1, Landroid/graphics/Bitmap;

    if-eqz p2, :cond_2

    check-cast p1, Landroid/graphics/Bitmap;

    goto :goto_0

    :cond_2
    move-object p1, v1

    :goto_0"""
lc2_asbmp_new = """    .line 33
    iget-object p2, p0, Lio/github/genie/originos/LayerCapture;->asBitmap:Ljava/lang/reflect/Method;

    invoke-static {p1, p2}, Lio/github/genie/originos/GeniePerf;->extractBitmapAndClose(Ljava/lang/Object;Ljava/lang/reflect/Method;)Landroid/graphics/Bitmap;

    move-result-object p1"""
assert lc2_src.count(lc2_asbmp_old) == 1, "LayerCapture asBitmap anchor not uniquely found"
lc2_src = lc2_src.replace(lc2_asbmp_old, lc2_asbmp_new, 1)

lc2_secure_old = """    :cond_6
    new-instance p0, Lio/github/genie/originos/LayerCapture$SecureContent;"""
lc2_secure_new = """    :cond_6
    invoke-static {p1}, Lio/github/genie/originos/GeniePerf;->closeScreenshotBuffer(Ljava/lang/Object;)V

    new-instance p0, Lio/github/genie/originos/LayerCapture$SecureContent;"""
assert lc2_src.count(lc2_secure_old) == 1, "LayerCapture SecureContent anchor not uniquely found"
lc2_src = lc2_src.replace(lc2_secure_old, lc2_secure_new, 1)

lc2_reject_anchor = """    :cond_4
    return-object v1

    :cond_5"""
assert lc2_src.count(lc2_reject_anchor) == 1, "LayerCapture reject anchor not uniquely found"
lc2_src = lc2_src.replace(
    lc2_reject_anchor,
    """    :cond_4
    invoke-static {p1}, Lio/github/genie/originos/GeniePerf;->recycleQuietly(Landroid/graphics/Bitmap;)V

    return-object v1

    :cond_5""",
    1,
)
lc2_path.write_text(lc2_src, encoding="utf-8")

# 1h-4. GenieSession.smali: dynamic refresh-rate lookahead, smart recapture cadence, close all Transactions
gs_path = apk_dir / "smali/io/github/genie/originos/GenieSession.smali"
gs_src = gs_path.read_text(encoding="utf-8")

behind_old = """.method private final behind(D)D
    .locals 6

    .line 201
    iget-boolean v0, p0, Lio/github/genie/originos/GenieSession;->drawing:Z

    if-eqz v0, :cond_0

    iget-wide v1, p0, Lio/github/genie/originos/GenieSession;->caught:D

    add-double/2addr v1, p1

    iput-wide v1, p0, Lio/github/genie/originos/GenieSession;->caught:D

    :cond_0
    if-eqz v0, :cond_1

    .line 202
    iget-wide p1, p0, Lio/github/genie/originos/GenieSession;->lateBy:D

    goto :goto_0

    :cond_1
    iget-object v0, p0, Lio/github/genie/originos/GenieSession;->track:Lio/github/genie/originos/WindowMotion;

    invoke-virtual {v0}, Lio/github/genie/originos/WindowMotion;->getElapsed()D

    move-result-wide v0

    add-double/2addr v0, p1

    const-wide p1, 0x3f926e978d4fdf3bL    # 0.018

    add-double/2addr p1, v0"""
behind_new = """.method private final behind(DD)D
    .locals 6

    .line 201
    iget-boolean v0, p0, Lio/github/genie/originos/GenieSession;->drawing:Z

    if-eqz v0, :cond_0

    iget-wide v1, p0, Lio/github/genie/originos/GenieSession;->caught:D

    add-double/2addr v1, p1

    iput-wide v1, p0, Lio/github/genie/originos/GenieSession;->caught:D

    :cond_0
    if-eqz v0, :cond_1

    .line 202
    iget-wide p1, p0, Lio/github/genie/originos/GenieSession;->lateBy:D

    goto :goto_0

    :cond_1
    iget-object v0, p0, Lio/github/genie/originos/GenieSession;->track:Lio/github/genie/originos/WindowMotion;

    invoke-virtual {v0}, Lio/github/genie/originos/WindowMotion;->getElapsed()D

    move-result-wide v0

    add-double/2addr v0, p1

    add-double p1, v0, p3"""
assert gs_src.count(behind_old) == 1, "GenieSession.behind anchor not uniquely found"
gs_src = gs_src.replace(behind_old, behind_new, 1)

ahead_call_old = """    iget-object v9, v1, Lio/github/genie/originos/GenieSession;->track:Lio/github/genie/originos/WindowMotion;

    invoke-direct {v1, v6, v7}, Lio/github/genie/originos/GenieSession;->behind(D)D

    move-result-wide v10

    const-wide v12, 0x3f926e978d4fdf3bL    # 0.018

    sub-double v20, v12, v10"""
ahead_call_new = """    iget-object v9, v1, Lio/github/genie/originos/GenieSession;->track:Lio/github/genie/originos/WindowMotion;

    invoke-static {v1, v3}, Lio/github/genie/originos/GeniePerf;->lookaheadSeconds(Ljava/lang/Object;Landroid/view/Choreographer$FrameData;)D

    move-result-wide v12

    invoke-direct {v1, v6, v7, v12, v13}, Lio/github/genie/originos/GenieSession;->behind(DD)D

    move-result-wide v10

    sub-double v20, v12, v10"""
assert gs_src.count(ahead_call_old) == 1, "GenieSession.onVsync ahead anchor not uniquely found"
gs_src = gs_src.replace(ahead_call_old, ahead_call_new, 1)

recap_old = """    iget-boolean v0, v1, Lio/github/genie/originos/GenieSession;->recapture:Z

    if-nez v0, :cond_b

    if-eqz v9, :cond_c

    iget v0, v1, Lio/github/genie/originos/GenieSession;->ticks:I

    rem-int/lit8 v0, v0, 0x4

    if-nez v0, :cond_c

    :cond_b
    invoke-direct {v1}, Lio/github/genie/originos/GenieSession;->grab()V"""
recap_new = """    iget-boolean v0, v1, Lio/github/genie/originos/GenieSession;->recapture:Z

    iget-boolean v2, v1, Lio/github/genie/originos/GenieSession;->seen:Z

    iget v4, v1, Lio/github/genie/originos/GenieSession;->ticks:I

    invoke-static {v0, v9, v2, v4, v7}, Lio/github/genie/originos/GeniePerf;->shouldRecapture(ZZZIF)Z

    move-result v0

    if-eqz v0, :cond_c

    invoke-direct {v1}, Lio/github/genie/originos/GenieSession;->grab()V"""
assert gs_src.count(recap_old) == 1, "GenieSession.onVsync recapture anchor not uniquely found"
gs_src = gs_src.replace(recap_old, recap_new, 1)

gs_src, tx_n = re.subn(
    r"invoke-virtual \{([vp]\d+)\}, Landroid/view/SurfaceControl\$Transaction;->apply\(\)V",
    r"invoke-static {\1}, Lio/github/genie/originos/GeniePerf;->applyAndClose(Landroid/view/SurfaceControl$Transaction;)V",
    gs_src,
)
assert tx_n == 10, f"Expected 10 Transaction.apply() sites in GenieSession.smali, got {tx_n}"

# 1h-5. GenieSession.smali: thread priority separation (-8 render/present, 0 capture) + ADPF session lifecycle
gs_render_old = """.method private static final render_delegate$lambda$0()Landroid/os/Handler;
    .locals 3

    .line 640
    new-instance v0, Landroid/os/HandlerThread;

    const-string v1, "genie"

    const/4 v2, -0x4

    invoke-direct {v0, v1, v2}, Landroid/os/HandlerThread;-><init>(Ljava/lang/String;I)V

    invoke-virtual {v0}, Landroid/os/HandlerThread;->start()V

    invoke-virtual {v0}, Landroid/os/HandlerThread;->getLooper()Landroid/os/Looper;

    move-result-object v0

    new-instance v1, Landroid/os/Handler;

    invoke-direct {v1, v0}, Landroid/os/Handler;-><init>(Landroid/os/Looper;)V

    return-object v1
.end method"""
gs_render_new = """.method private static final render_delegate$lambda$0()Landroid/os/Handler;
    .locals 2

    const-string v0, "genie"

    const/4 v1, 0x1

    invoke-static {v0, v1}, Lio/github/genie/originos/GeniePerf;->startWorker(Ljava/lang/String;Z)Landroid/os/Handler;

    move-result-object v0

    return-object v0
.end method"""
assert gs_src.count(gs_render_old) == 1, "GenieSession.render_delegate anchor not uniquely found"
gs_src = gs_src.replace(gs_render_old, gs_render_new, 1)

gs_pres_old = """.method private static final presenter_delegate$lambda$0()Landroid/os/Handler;
    .locals 3

    .line 644
    new-instance v0, Landroid/os/HandlerThread;

    const-string v1, "genie-present"

    const/4 v2, -0x4

    invoke-direct {v0, v1, v2}, Landroid/os/HandlerThread;-><init>(Ljava/lang/String;I)V

    invoke-virtual {v0}, Landroid/os/HandlerThread;->start()V

    invoke-virtual {v0}, Landroid/os/HandlerThread;->getLooper()Landroid/os/Looper;

    move-result-object v0

    new-instance v1, Landroid/os/Handler;

    invoke-direct {v1, v0}, Landroid/os/Handler;-><init>(Landroid/os/Looper;)V

    return-object v1
.end method"""
gs_pres_new = """.method private static final presenter_delegate$lambda$0()Landroid/os/Handler;
    .locals 2

    const-string v0, "genie-present"

    const/4 v1, 0x0

    invoke-static {v0, v1}, Lio/github/genie/originos/GeniePerf;->startWorker(Ljava/lang/String;Z)Landroid/os/Handler;

    move-result-object v0

    return-object v0
.end method"""
assert gs_src.count(gs_pres_old) == 1, "GenieSession.presenter_delegate anchor not uniquely found"
gs_src = gs_src.replace(gs_pres_old, gs_pres_new, 1)

gs_cap_old = """.method private static final captures_delegate$lambda$0()Landroid/os/Handler;
    .locals 3

    .line 643
    new-instance v0, Landroid/os/HandlerThread;

    const-string v1, "genie-capture"

    const/4 v2, -0x4

    invoke-direct {v0, v1, v2}, Landroid/os/HandlerThread;-><init>(Ljava/lang/String;I)V

    invoke-virtual {v0}, Landroid/os/HandlerThread;->start()V

    invoke-virtual {v0}, Landroid/os/HandlerThread;->getLooper()Landroid/os/Looper;

    move-result-object v0

    new-instance v1, Landroid/os/Handler;

    invoke-direct {v1, v0}, Landroid/os/Handler;-><init>(Landroid/os/Looper;)V

    return-object v1
.end method"""
gs_cap_new = """.method private static final captures_delegate$lambda$0()Landroid/os/Handler;
    .locals 1

    invoke-static {}, Lio/github/genie/originos/GeniePerf;->startCaptureWorker()Landroid/os/Handler;

    move-result-object v0

    return-object v0
.end method"""
assert gs_src.count(gs_cap_old) == 1, "GenieSession.captures_delegate anchor not uniquely found"
gs_src = gs_src.replace(gs_cap_old, gs_cap_new, 1)

gs_begin_old = """.method private static final begin$lambda$0(Lio/github/genie/originos/GenieSession;)V
    .locals 2

    .line 164
    invoke-static {}, Landroid/view/Choreographer;->getInstance()Landroid/view/Choreographer;"""
gs_begin_new = """.method private static final begin$lambda$0(Lio/github/genie/originos/GenieSession;)V
    .locals 2

    invoke-static {p0}, Lio/github/genie/originos/GeniePerf;->onAnimationBegin(Ljava/lang/Object;)V

    .line 164
    invoke-static {}, Landroid/view/Choreographer;->getInstance()Landroid/view/Choreographer;"""
assert gs_src.count(gs_begin_old) == 1, "GenieSession.begin$lambda$0 anchor not uniquely found"
gs_src = gs_src.replace(gs_begin_old, gs_begin_new, 1)

gs_fin_old = """.method private static final finish$lambda$0(Lio/github/genie/originos/GenieSession;)V
    .locals 10

    .line 528
    iget-object v0, p0, Lio/github/genie/originos/GenieSession;->choreographer:Landroid/view/Choreographer;"""
gs_fin_new = """.method private static final finish$lambda$0(Lio/github/genie/originos/GenieSession;)V
    .locals 10

    invoke-static {p0}, Lio/github/genie/originos/GeniePerf;->onAnimationEnd(Ljava/lang/Object;)V

    .line 528
    iget-object v0, p0, Lio/github/genie/originos/GenieSession;->choreographer:Landroid/view/Choreographer;"""
assert gs_src.count(gs_fin_old) == 1, "GenieSession.finish$lambda$0 anchor not uniquely found"
gs_src = gs_src.replace(gs_fin_old, gs_fin_new, 1)

# 1h-6. GenieSession.paint$lambda$0: Single-Pass Analytic AA drawRect + FlyingIcon composite (Optimized)
#       or authentic upstream concave drawPath pipeline (Original 1.8) via GeniePerf.drawFrame()
gs_paint_old = re.compile(
    r"\.method private static final paint\$lambda\$0\("
    r"Lio/github/genie/originos/GenieSession;FFLandroid/graphics/Canvas;\)Lkotlin/Unit;"
    r"[\s\S]*?^\.end method$",
    flags=re.MULTILINE,
)
gs_paint_new = """.method private static final paint$lambda$0(Lio/github/genie/originos/GenieSession;FFLandroid/graphics/Canvas;)Lkotlin/Unit;
    .locals 11

    move-object v0, p3

    iget-object v1, p0, Lio/github/genie/originos/GenieSession;->sheet:Lio/github/genie/originos/Sheet;

    iget-object v2, p0, Lio/github/genie/originos/GenieSession;->geometry:Lio/github/genie/originos/WindowGeometry;

    iget-object v3, p0, Lio/github/genie/originos/GenieSession;->page:Landroid/graphics/RuntimeShader;

    iget-object v4, p0, Lio/github/genie/originos/GenieSession;->shader:Landroid/graphics/BitmapShader;

    iget-object v5, p0, Lio/github/genie/originos/GenieSession;->paint:Landroid/graphics/Paint;

    iget-object v6, p0, Lio/github/genie/originos/GenieSession;->outline:Landroid/graphics/Path;

    iget-object v7, p0, Lio/github/genie/originos/GenieSession;->icon:Lio/github/genie/originos/FlyingIcon;

    move v8, p1

    move v9, p2

    if-eqz v7, :no_icon

    invoke-direct {p0}, Lio/github/genie/originos/GenieSession;->iconSize()F

    move-result v10

    goto :call_draw

    :no_icon
    const/4 v10, 0x0

    :call_draw
    invoke-static/range {v0 .. v10}, Lio/github/genie/originos/GeniePerf;->drawFrame(Landroid/graphics/Canvas;Lio/github/genie/originos/Sheet;Lio/github/genie/originos/WindowGeometry;Landroid/graphics/RuntimeShader;Landroid/graphics/BitmapShader;Landroid/graphics/Paint;Landroid/graphics/Path;Lio/github/genie/originos/FlyingIcon;FFF)V

    sget-object p0, Lkotlin/Unit;->INSTANCE:Lkotlin/Unit;

    return-object p0
.end method"""
gs_src, paint_n = gs_paint_old.subn(gs_paint_new, gs_src)
assert paint_n == 1, f"Expected 1 GenieSession.paint$lambda$0 replacement, got {paint_n}"

# 1h-6b. GenieSession: linear filter on captured BitmapShader + deferred refcounted VRAM recycle
#        + RuntimeShader pool return on releaseOverlay
gs_sf_old = """    invoke-virtual {v0, v1}, Landroid/graphics/BitmapShader;->setLocalMatrix(Landroid/graphics/Matrix;)V

    return-object v0"""
gs_sf_new = """    invoke-virtual {v0, v1}, Landroid/graphics/BitmapShader;->setLocalMatrix(Landroid/graphics/Matrix;)V

    invoke-static {v0}, Lio/github/genie/originos/GeniePerf;->setLinearFilter(Landroid/graphics/BitmapShader;)V

    return-object v0"""
assert gs_src.count(gs_sf_old) == 1, "GenieSession.shaderFor anchor not uniquely found"
gs_src = gs_src.replace(gs_sf_old, gs_sf_new, 1)

gs_cap_rep_old = """    iput-boolean v0, p0, Lio/github/genie/originos/GenieSession;->seen:Z

    .line 392
    invoke-direct {p0, p1}, Lio/github/genie/originos/GenieSession;->shaderFor(Landroid/graphics/Bitmap;)Landroid/graphics/BitmapShader;"""
gs_cap_rep_new = """    iput-boolean v0, p0, Lio/github/genie/originos/GenieSession;->seen:Z

    invoke-static {p0, p1}, Lio/github/genie/originos/GeniePerf;->onCaptureReplaced(Ljava/lang/Object;Landroid/graphics/Bitmap;)V

    .line 392
    invoke-direct {p0, p1}, Lio/github/genie/originos/GenieSession;->shaderFor(Landroid/graphics/Bitmap;)Landroid/graphics/BitmapShader;"""
assert gs_src.count(gs_cap_rep_old) == 1, "GenieSession.captured replace anchor not uniquely found"
gs_src = gs_src.replace(gs_cap_rep_old, gs_cap_rep_new, 1)

gs_inh_old = """    iget-object v1, v0, Lio/github/genie/originos/GenieSession;->shader:Landroid/graphics/BitmapShader;

    iput-object v1, p0, Lio/github/genie/originos/GenieSession;->shader:Landroid/graphics/BitmapShader;"""
gs_inh_new = """    iget-object v1, v0, Lio/github/genie/originos/GenieSession;->shader:Landroid/graphics/BitmapShader;

    iput-object v1, p0, Lio/github/genie/originos/GenieSession;->shader:Landroid/graphics/BitmapShader;

    invoke-static {p0, v0}, Lio/github/genie/originos/GeniePerf;->onSessionInherit(Ljava/lang/Object;Ljava/lang/Object;)V"""
assert gs_src.count(gs_inh_old) == 1, "GenieSession.inherit anchor not uniquely found"
gs_src = gs_src.replace(gs_inh_old, gs_inh_new, 1)

gs_rel_ov_old = """    .line 573
    iget-object v0, p0, Lio/github/genie/originos/GenieSession;->frames:Lio/github/genie/originos/FramePool;

    invoke-virtual {v0}, Lio/github/genie/originos/FramePool;->close()V

    const/4 v0, 0x0"""
gs_rel_ov_new = """    .line 573
    iget-object v0, p0, Lio/github/genie/originos/GenieSession;->frames:Lio/github/genie/originos/FramePool;

    invoke-virtual {v0}, Lio/github/genie/originos/FramePool;->close()V

    iget-object v1, p0, Lio/github/genie/originos/GenieSession;->page:Landroid/graphics/RuntimeShader;

    invoke-static {v1}, Lio/github/genie/originos/GeniePerf;->returnPageShader(Landroid/graphics/RuntimeShader;)V

    invoke-static {p0}, Lio/github/genie/originos/GeniePerf;->onSessionRelease(Ljava/lang/Object;)V

    const/4 v0, 0x0"""
assert gs_src.count(gs_rel_ov_old) == 1, "GenieSession.releaseOverlay anchor not uniquely found"
gs_src = gs_src.replace(gs_rel_ov_old, gs_rel_ov_new, 1)

# 1h-7. GenieSession.show() & onVsync(): seamless reversible native handoff once opening warp settles
#       so OriginOS 6's app StatusBar (child of appLeash) switches to 100% native resolution immediately
#       instead of sitting behind 0.75x Genie overlay for ~300 ms during sfanim's invisible settle tail.
gs_show_old = """    iget-boolean v1, p0, Lio/github/genie/originos/GenieSession;->ended:Z

    const/4 v2, 0x0

    if-nez v1, :cond_5

    iget-boolean v1, p0, Lio/github/genie/originos/GenieSession;->stock:Z

    if-eqz v1, :cond_0

    goto :goto_0"""
gs_show_new = """    iget-boolean v1, p0, Lio/github/genie/originos/GenieSession;->ended:Z

    const/4 v2, 0x0

    if-nez v1, :cond_5

    iget-boolean v1, p0, Lio/github/genie/originos/GenieSession;->stock:Z

    if-nez v1, :cond_5

    iget-boolean v1, p0, Lio/github/genie/originos/GenieSession;->invisible:Z

    if-eqz v1, :cond_0

    goto :goto_0"""
assert gs_src.count(gs_show_old) == 1, "GenieSession.show invisible guard anchor not uniquely found"
gs_src = gs_src.replace(gs_show_old, gs_show_new, 1)

gs_settle_call_old = """    iget-boolean v0, v1, Lio/github/genie/originos/GenieSession;->invisible:Z

    if-eqz v0, :cond_a

    goto :goto_2

    .line 244
    :cond_a
    iget-boolean v0, v1, Lio/github/genie/originos/GenieSession;->recapture:Z"""
gs_settle_call_new = """    iget-boolean v0, v1, Lio/github/genie/originos/GenieSession;->invisible:Z

    if-eqz v0, :cond_a

    goto :cond_invisible_pause

    .line 244
    :cond_a
    if-eqz v9, :cond_settle_done

    invoke-direct {v1, v6, v7}, Lio/github/genie/originos/GenieSession;->settleOpening(FF)Z

    move-result v0

    if-eqz v0, :cond_settle_done

    :cond_invisible_pause
    invoke-static {}, Lio/github/genie/originos/GeniePerf;->shouldPauseInvisibleVsync()Z

    move-result v0

    if-eqz v0, :goto_2

    return-void

    :cond_settle_done
    iget-boolean v0, v1, Lio/github/genie/originos/GenieSession;->recapture:Z"""
assert gs_src.count(gs_settle_call_old) == 1, "GenieSession.onVsync settleOpening call anchor not uniquely found"
gs_src = gs_src.replace(gs_settle_call_old, gs_settle_call_new, 1)

gs_rev_old = """.method public final reverse(ZLio/github/genie/originos/LegSpec;)V
    .locals 2

    .line 177
    iget-object v0, p0, Lio/github/genie/originos/GenieSession;->lock:Ljava/lang/Object;

    monitor-enter v0

    .line 178
    :try_start_0
    iget-object v1, p0, Lio/github/genie/originos/GenieSession;->track:Lio/github/genie/originos/WindowMotion;

    if-nez p2, :cond_0

    sget-object p2, Lio/github/genie/originos/LegSpec;->Companion:Lio/github/genie/originos/LegSpec$Companion;

    invoke-virtual {p2, p1}, Lio/github/genie/originos/LegSpec$Companion;->default(Z)Lio/github/genie/originos/LegSpec;

    move-result-object p2

    :cond_0
    invoke-virtual {v1, p1, p2}, Lio/github/genie/originos/WindowMotion;->reverse(ZLio/github/genie/originos/LegSpec;)V

    const/4 p1, 0x1

    .line 179
    iput-boolean p1, p0, Lio/github/genie/originos/GenieSession;->turned:Z

    .line 180
    iget-boolean p1, p0, Lio/github/genie/originos/GenieSession;->leaving:Z

    if-eqz p1, :cond_1

    const/4 p1, 0x0

    .line 181
    iput-boolean p1, p0, Lio/github/genie/originos/GenieSession;->leaving:Z

    .line 182
    iput-boolean p1, p0, Lio/github/genie/originos/GenieSession;->invisible:Z

    .line 183
    iput-boolean p1, p0, Lio/github/genie/originos/GenieSession;->covering:Z

    .line 185
    :cond_1
    sget-object p0, Lkotlin/Unit;->INSTANCE:Lkotlin/Unit;
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    .line 177
    monitor-exit v0

    return-void

    :catchall_0
    move-exception p0

    monitor-exit v0

    throw p0
.end method"""
gs_rev_new = """.method public final reverse(ZLio/github/genie/originos/LegSpec;)V
    .locals 3

    .line 177
    iget-object v0, p0, Lio/github/genie/originos/GenieSession;->lock:Ljava/lang/Object;

    monitor-enter v0

    .line 178
    :try_start_0
    iget-object v1, p0, Lio/github/genie/originos/GenieSession;->track:Lio/github/genie/originos/WindowMotion;

    if-nez p2, :cond_0

    sget-object p2, Lio/github/genie/originos/LegSpec;->Companion:Lio/github/genie/originos/LegSpec$Companion;

    invoke-virtual {p2, p1}, Lio/github/genie/originos/LegSpec$Companion;->default(Z)Lio/github/genie/originos/LegSpec;

    move-result-object p2

    :cond_0
    invoke-virtual {v1, p1, p2}, Lio/github/genie/originos/WindowMotion;->reverse(ZLio/github/genie/originos/LegSpec;)V

    const/4 p1, 0x1

    .line 179
    iput-boolean p1, p0, Lio/github/genie/originos/GenieSession;->turned:Z

    .line 180
    const/4 v2, 0x0

    iget-boolean p1, p0, Lio/github/genie/originos/GenieSession;->leaving:Z

    if-eqz p1, :cond_1

    const/4 p1, 0x0

    .line 181
    iput-boolean p1, p0, Lio/github/genie/originos/GenieSession;->leaving:Z

    .line 182
    iput-boolean p1, p0, Lio/github/genie/originos/GenieSession;->invisible:Z

    .line 183
    iput-boolean p1, p0, Lio/github/genie/originos/GenieSession;->covering:Z

    const/4 v2, 0x1

    .line 185
    :cond_1
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    .line 177
    monitor-exit v0

    if-eqz v2, :cond_done

    invoke-static {p0}, Lio/github/genie/originos/GeniePerf;->resumeVsyncOnRender(Landroid/view/Choreographer$VsyncCallback;)V

    :cond_done
    return-void

    :catchall_0
    move-exception v1

    monitor-exit v0

    throw v1
.end method"""
assert gs_src.count(gs_rev_old) == 1, "GenieSession.reverse anchor not uniquely found"
gs_src = gs_src.replace(gs_rev_old, gs_rev_new, 1)

gs_settle_method = """

.method private final settleOpening(FF)Z
    .locals 6

    iget-boolean v0, p0, Lio/github/genie/originos/GenieSession;->seen:Z

    const/4 v1, 0x0

    if-nez v0, :cond_0

    return v1

    :cond_0
    iget v3, p0, Lio/github/genie/originos/GenieSession;->drawn:I

    iget v2, p0, Lio/github/genie/originos/GenieSession;->cover:F

    iget-object v4, p0, Lio/github/genie/originos/GenieSession;->geometry:Lio/github/genie/originos/WindowGeometry;

    iget-object v5, p0, Lio/github/genie/originos/GenieSession;->sheet:Lio/github/genie/originos/Sheet;

    move v0, p1

    move v1, p2

    invoke-static/range {v0 .. v5}, Lio/github/genie/originos/GeniePerf;->isOpeningFlat(FFFILio/github/genie/originos/WindowGeometry;Lio/github/genie/originos/Sheet;)Z

    move-result v0

    const/4 v1, 0x0

    if-nez v0, :cond_1

    return v1

    :cond_1
    iget-object v0, p0, Lio/github/genie/originos/GenieSession;->lock:Ljava/lang/Object;

    monitor-enter v0

    :try_start_0
    iget-boolean v2, p0, Lio/github/genie/originos/GenieSession;->ended:Z

    if-nez v2, :cond_3

    iget-boolean v2, p0, Lio/github/genie/originos/GenieSession;->stock:Z

    if-nez v2, :cond_3

    iget-boolean v2, p0, Lio/github/genie/originos/GenieSession;->leaving:Z

    if-nez v2, :cond_3

    iget-boolean v2, p0, Lio/github/genie/originos/GenieSession;->turned:Z

    if-nez v2, :cond_3

    iget-boolean v2, p0, Lio/github/genie/originos/GenieSession;->covering:Z

    if-eqz v2, :cond_3

    iget-boolean v2, p0, Lio/github/genie/originos/GenieSession;->hosted:Z

    if-eqz v2, :cond_3

    iget-object v2, p0, Lio/github/genie/originos/GenieSession;->previous:Lio/github/genie/originos/GenieSession;

    if-nez v2, :cond_3

    iget-object v2, p0, Lio/github/genie/originos/GenieSession;->track:Lio/github/genie/originos/WindowMotion;

    invoke-virtual {v2}, Lio/github/genie/originos/WindowMotion;->getOpening()Z

    move-result v2

    if-nez v2, :cond_2

    goto :goto_0

    :cond_2
    const/4 v2, 0x1

    iput-boolean v2, p0, Lio/github/genie/originos/GenieSession;->leaving:Z

    iput-boolean v2, p0, Lio/github/genie/originos/GenieSession;->invisible:Z

    iput-boolean v1, p0, Lio/github/genie/originos/GenieSession;->covering:Z

    iget-object v3, p0, Lio/github/genie/originos/GenieSession;->holder:Landroid/view/SurfaceControl;

    iget-object v4, p0, Lio/github/genie/originos/GenieSession;->overlay:Landroid/view/SurfaceControl;

    invoke-static {v3, v4}, Lio/github/genie/originos/GeniePerf;->revealHolder(Landroid/view/SurfaceControl;Landroid/view/SurfaceControl;)V
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    monitor-exit v0

    return v2

    :cond_3
    :goto_0
    monitor-exit v0

    return v1

    :catchall_0
    move-exception v1

    monitor-exit v0

    throw v1
.end method
"""
gs_src = gs_src + gs_settle_method

# 1h-8. GenieSession.shift() & yieldToPage(): keep closing Genie animation visible while
#       translating overlay in lockstep with horizontal workspace scroll (fixes closing animation
#       vanishing immediately on OriginOS 5/6/7 even on a light sideways swipe that bounces back).
gs_yield_old = """.method private final yieldToPage()V
    .locals 5

    .line 344
    iget-object v0, p0, Lio/github/genie/originos/GenieSession;->lock:Ljava/lang/Object;

    monitor-enter v0

    .line 345
    :try_start_0
    iget-boolean v1, p0, Lio/github/genie/originos/GenieSession;->ended:Z

    if-nez v1, :cond_1

    iget-boolean v1, p0, Lio/github/genie/originos/GenieSession;->stock:Z

    if-nez v1, :cond_1

    iget-boolean v1, p0, Lio/github/genie/originos/GenieSession;->leaving:Z

    if-nez v1, :cond_1

    iget-boolean v1, p0, Lio/github/genie/originos/GenieSession;->shifted:Z

    if-eqz v1, :cond_1

    iget-object v1, p0, Lio/github/genie/originos/GenieSession;->track:Lio/github/genie/originos/WindowMotion;

    invoke-virtual {v1}, Lio/github/genie/originos/WindowMotion;->getOpening()Z

    move-result v1

    if-nez v1, :cond_1

    iget-object v1, p0, Lio/github/genie/originos/GenieSession;->track:Lio/github/genie/originos/WindowMotion;

    invoke-virtual {v1}, Lio/github/genie/originos/WindowMotion;->getOpenness()F

    move-result v1

    const v2, 0x3d75c28f    # 0.06f

    cmpl-float v1, v1, v2

    if-lez v1, :cond_0

    goto :goto_0

    :cond_0
    const/4 v1, 0x1

    .line 346
    iput-boolean v1, p0, Lio/github/genie/originos/GenieSession;->leaving:Z

    .line 347
    new-instance v2, Landroid/view/SurfaceControl$Transaction;

    invoke-direct {v2}, Landroid/view/SurfaceControl$Transaction;-><init>()V

    iget-object v3, p0, Lio/github/genie/originos/GenieSession;->overlay:Landroid/view/SurfaceControl;

    const/4 v4, 0x0

    invoke-virtual {v2, v3, v4}, Landroid/view/SurfaceControl$Transaction;->setAlpha(Landroid/view/SurfaceControl;F)Landroid/view/SurfaceControl$Transaction;

    move-result-object v2

    invoke-static {v2}, Lio/github/genie/originos/GeniePerf;->applyAndClose(Landroid/view/SurfaceControl$Transaction;)V

    .line 348
    iput-boolean v1, p0, Lio/github/genie/originos/GenieSession;->invisible:Z

    .line 349
    :cond_1
    :goto_0
    sget-object p0, Lkotlin/Unit;->INSTANCE:Lkotlin/Unit;
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    .line 344
    monitor-exit v0

    return-void

    :catchall_0
    move-exception p0

    monitor-exit v0

    throw p0
.end method"""
gs_yield_new = """.method private final yieldToPage()V
    .locals 0

    return-void
.end method"""
assert gs_src.count(gs_yield_old) == 1, "GenieSession.yieldToPage anchor not uniquely found"
gs_src = gs_src.replace(gs_yield_old, gs_yield_new, 1)

gs_shift_old = """.method public final shift(FF)V
    .locals 3

    .line 337
    iget-object v0, p0, Lio/github/genie/originos/GenieSession;->lock:Ljava/lang/Object;

    monitor-enter v0

    .line 338
    :try_start_0
    iget-boolean v1, p0, Lio/github/genie/originos/GenieSession;->ended:Z

    if-nez v1, :cond_2

    iget-boolean v1, p0, Lio/github/genie/originos/GenieSession;->stock:Z

    if-eqz v1, :cond_0

    goto :goto_1

    :cond_0
    const/4 v1, 0x0

    cmpg-float v2, p1, v1

    if-nez v2, :cond_1

    cmpg-float v1, p2, v1

    if-nez v1, :cond_1

    const/4 v1, 0x0

    goto :goto_0

    :cond_1
    const/4 v1, 0x1

    .line 339
    :goto_0
    iput-boolean v1, p0, Lio/github/genie/originos/GenieSession;->shifted:Z

    .line 340
    new-instance v1, Landroid/view/SurfaceControl$Transaction;

    invoke-direct {v1}, Landroid/view/SurfaceControl$Transaction;-><init>()V

    iget-object v2, p0, Lio/github/genie/originos/GenieSession;->overlay:Landroid/view/SurfaceControl;

    invoke-virtual {v1, v2, p1, p2}, Landroid/view/SurfaceControl$Transaction;->setPosition(Landroid/view/SurfaceControl;FF)Landroid/view/SurfaceControl$Transaction;

    move-result-object p1

    invoke-static {p1}, Lio/github/genie/originos/GeniePerf;->applyAndClose(Landroid/view/SurfaceControl$Transaction;)V

    .line 341
    invoke-direct {p0}, Lio/github/genie/originos/GenieSession;->yieldToPage()V

    .line 342
    :cond_2
    :goto_1
    sget-object p0, Lkotlin/Unit;->INSTANCE:Lkotlin/Unit;
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    .line 337
    monitor-exit v0

    return-void

    :catchall_0
    move-exception p0

    monitor-exit v0

    throw p0
.end method"""
gs_shift_new = """.method public final shift(FF)V
    .locals 2

    iget-object v0, p0, Lio/github/genie/originos/GenieSession;->lock:Ljava/lang/Object;

    monitor-enter v0

    :try_start_0
    iget-boolean v1, p0, Lio/github/genie/originos/GenieSession;->ended:Z

    if-nez v1, :cond_0

    iget-boolean v1, p0, Lio/github/genie/originos/GenieSession;->stock:Z

    if-nez v1, :cond_0

    invoke-static {p1, p2}, Lio/github/genie/originos/GeniePerf;->isShiftedOffset(FF)Z

    move-result v1

    iput-boolean v1, p0, Lio/github/genie/originos/GenieSession;->shifted:Z

    iget-object v1, p0, Lio/github/genie/originos/GenieSession;->overlay:Landroid/view/SurfaceControl;

    invoke-static {v1, p1, p2}, Lio/github/genie/originos/GeniePerf;->applyShift(Landroid/view/SurfaceControl;FF)V
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    :cond_0
    monitor-exit v0

    return-void

    :catchall_0
    move-exception v1

    monitor-exit v0

    throw v1
.end method"""
assert gs_src.count(gs_shift_old) == 1, "GenieSession.shift anchor not uniquely found"
gs_src = gs_src.replace(gs_shift_old, gs_shift_new, 1)

# 1h-9. GenieSession.<init> & grab(): capture-matched 0.75x overlay buffer (HWC hardware upscaled
#       for -44% GPU fillrate/bandwidth/VRAM) + skip redundant RenderThread 16x16 probe on clean closes.
gs_ov_old = """    .line 69
    invoke-virtual {p3}, Lio/github/genie/originos/WindowGeometry;->getWidth()I

    move-result v0

    invoke-virtual {p3}, Lio/github/genie/originos/WindowGeometry;->getHeight()I

    move-result v1

    invoke-virtual {p1, v0, v1}, Landroid/view/SurfaceControl$Builder;->setBufferSize(II)Landroid/view/SurfaceControl$Builder;

    move-result-object p1

    const/4 v0, -0x3

    invoke-virtual {p1, v0}, Landroid/view/SurfaceControl$Builder;->setFormat(I)Landroid/view/SurfaceControl$Builder;

    move-result-object p1

    invoke-virtual {p1}, Landroid/view/SurfaceControl$Builder;->build()Landroid/view/SurfaceControl;

    move-result-object p1

    const-string v0, "build(...)"

    invoke-static {p1, v0}, Lkotlin/jvm/internal/Intrinsics;->checkNotNullExpressionValue(Ljava/lang/Object;Ljava/lang/String;)V

    iput-object p1, p0, Lio/github/genie/originos/GenieSession;->overlay:Landroid/view/SurfaceControl;

    .line 70
    new-instance v0, Lio/github/genie/originos/FramePool;

    invoke-virtual {p3}, Lio/github/genie/originos/WindowGeometry;->getWidth()I

    move-result v1

    invoke-virtual {p3}, Lio/github/genie/originos/WindowGeometry;->getHeight()I

    move-result p3"""
gs_ov_new = """    .line 69
    invoke-virtual {p3}, Lio/github/genie/originos/WindowGeometry;->getWidth()I

    move-result v0

    invoke-static {v0}, Lio/github/genie/originos/GeniePerf;->overlayDimension(I)I

    move-result v0

    invoke-virtual {p3}, Lio/github/genie/originos/WindowGeometry;->getHeight()I

    move-result v1

    invoke-static {v1}, Lio/github/genie/originos/GeniePerf;->overlayDimension(I)I

    move-result v1

    invoke-virtual {p1, v0, v1}, Landroid/view/SurfaceControl$Builder;->setBufferSize(II)Landroid/view/SurfaceControl$Builder;

    move-result-object p1

    const/4 v0, -0x3

    invoke-virtual {p1, v0}, Landroid/view/SurfaceControl$Builder;->setFormat(I)Landroid/view/SurfaceControl$Builder;

    move-result-object p1

    invoke-virtual {p1}, Landroid/view/SurfaceControl$Builder;->build()Landroid/view/SurfaceControl;

    move-result-object p1

    const-string v0, "build(...)"

    invoke-static {p1, v0}, Lkotlin/jvm/internal/Intrinsics;->checkNotNullExpressionValue(Ljava/lang/Object;Ljava/lang/String;)V

    iput-object p1, p0, Lio/github/genie/originos/GenieSession;->overlay:Landroid/view/SurfaceControl;

    .line 70
    new-instance v0, Lio/github/genie/originos/FramePool;

    invoke-virtual {p3}, Lio/github/genie/originos/WindowGeometry;->getWidth()I

    move-result v1

    invoke-static {v1}, Lio/github/genie/originos/GeniePerf;->overlayDimension(I)I

    move-result v1

    invoke-virtual {p3}, Lio/github/genie/originos/WindowGeometry;->getHeight()I

    move-result p3

    invoke-static {p3}, Lio/github/genie/originos/GeniePerf;->overlayDimension(I)I

    move-result p3"""
assert gs_src.count(gs_ov_old) == 1, "GenieSession.<init> overlay/FramePool size anchor not uniquely found"
gs_src = gs_src.replace(gs_ov_old, gs_ov_new, 1)

gs_grab_old = """    .line 368
    :cond_1
    :try_start_1
    iget-boolean v2, p0, Lio/github/genie/originos/GenieSession;->hosted:Z

    if-eqz v2, :cond_2

    iget-object v2, p0, Lio/github/genie/originos/GenieSession;->stage:Landroid/view/SurfaceControl;

    goto :goto_0

    :cond_2
    iget-object v2, p0, Lio/github/genie/originos/GenieSession;->leash:Landroid/view/SurfaceControl;
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0"""
gs_grab_new = """    .line 368
    :cond_1
    :try_start_1
    iget-object v2, p0, Lio/github/genie/originos/GenieSession;->track:Lio/github/genie/originos/WindowMotion;

    invoke-virtual {v2}, Lio/github/genie/originos/WindowMotion;->getOpening()Z

    move-result v2

    iget-object v3, p0, Lio/github/genie/originos/GenieSession;->previous:Lio/github/genie/originos/GenieSession;

    if-eqz v3, :cond_no_prev

    const/4 v3, 0x1

    goto :cond_skip_chk

    :cond_no_prev
    const/4 v3, 0x0

    :cond_skip_chk
    invoke-static {v0, v2, v3}, Lio/github/genie/originos/GeniePerf;->skipContentProbe(ZZZ)Z

    move-result v0

    iget-boolean v2, p0, Lio/github/genie/originos/GenieSession;->hosted:Z

    if-eqz v2, :cond_2

    iget-object v2, p0, Lio/github/genie/originos/GenieSession;->stage:Landroid/view/SurfaceControl;

    goto :goto_0

    :cond_2
    iget-object v2, p0, Lio/github/genie/originos/GenieSession;->leash:Landroid/view/SurfaceControl;
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0"""
assert gs_src.count(gs_grab_old) == 1, "GenieSession.grab skipContentProbe anchor not uniquely found"
gs_src = gs_src.replace(gs_grab_old, gs_grab_new, 1)

gs_path.write_text(gs_src, encoding="utf-8")

# 2. Update default English strings and write full VI, RU, ZH-CN, ZH-TW translations
strings = strings_path.read_text(encoding="utf-8")
old_desc = "Genie app open/close animation for the OriginOS 7 launcher"
new_desc = "Genie app open/close animation for OriginOS 5, 6 (CN &amp; Global) &amp; 7"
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
    <string name="gh_role_port">OriginOS 5/6 &amp; Global port</string>
    <string name="gh_role_orig">Original author · OS 7</string>
    <string name="gh_orig_repo_title">Original repository (OS 7)</string>
    <string name="upd_title">Update available</string>
    <string name="upd_install">Download &amp; install</string>
    <string name="upd_install_now">Install now</string>
    <string name="upd_downloading">Downloading… %1$d%% (%2$s / %3$s)</string>
    <string name="upd_downloading_indet">Downloading… %1$s</string>
    <string name="upd_perm_needed">Allow \"Install unknown apps\" for OriginGenie, then come back to install.</string>
    <string name="upd_failed">Download failed: %1$s</string>
    <string name="upd_cancel">Cancel</string>
    <string name="upd_close">Close</string>
    <string name="upd_no_notes">View full release notes on GitHub.</string>
    <string name="upd_tap_hint">Tap to update</string>
    <string name="gh_smooth_title">Download SmoothOrigin</string>
    <string name="gh_smooth_sub">Smooth app open/close for OriginOS</string>
    <string name="engine_mode_title">Engine mode</string>
    <string name="engine_mode_orig">Unoptimized (1.8)</string>
    <string name="engine_mode_opt">Optimized</string>
    <string name="engine_mode_desc_opt">Active: Ultra Smooth Engine v2.0 (single-pass analytic shader, tight HWC crop, per-slot ADPF + RenderThread, shader pooling, 16×16 GPU probe, zero-reflection MethodHandle, crisp StatusBar). Applies on next app open.</string>
    <string name="engine_mode_desc_orig">Active: Original 1.8 engine (13-fetch loop shader, no ADPF, fixed 18 ms lookahead, -4 priority, full-tail overlay). Open an app to compare.</string>
    <string name="engine_toast_opt">Switched to Optimized mode — open an app to compare</string>
    <string name="engine_toast_orig">Switched to Unoptimized (original 1.8) — open an app to compare</string>
    <string name="splash_section">Visual tip</string>
    <string name="splash_title">SplashScreen</string>
    <string name="splash_state_off">Off (Recommended) · Synced with Developer options</string>
    <string name="splash_state_on">On · Turn off for cleaner Genie animations</string>
    <string name="splash_note">Note: Turn off SplashScreen in your phone\\'s Developer options so the Genie app-opening animation looks cleaner and smoother. This toggle syncs directly with Developer options.</string>
    <string name="splash_open_dev">Open Developer options</string>
    <string name="splash_toast_off">SplashScreen turned off (synced with Developer options)</string>
    <string name="splash_toast_on">SplashScreen turned on (synced with Developer options)</string>
    <string name="splash_toast_fail">Could not toggle SplashScreen automatically. Enable the module in LSPosed (and restart launcher), grant root, or turn it off in Developer options.</string>
    <string name="splash_dev_fail">Enable Developer options in Settings &gt; About phone first.</string>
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
    <string name="description">Hiệu ứng mở/đóng ứng dụng kiểu Genie cho OriginOS 5, 6 (Nội địa &amp; Quốc tế) &amp; 7</string>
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
    <string name="gh_role_port">Port OriginOS 5/6 &amp; Quốc tế</string>
    <string name="gh_role_orig">Tác giả gốc · OS 7</string>
    <string name="gh_orig_repo_title">Kho gốc (OriginOS 7)</string>
    <string name="upd_title">Có bản cập nhật mới</string>
    <string name="upd_install">Tải và cài đặt</string>
    <string name="upd_install_now">Cài đặt ngay</string>
    <string name="upd_downloading">Đang tải… %1$d%% (%2$s / %3$s)</string>
    <string name="upd_downloading_indet">Đang tải… %1$s</string>
    <string name="upd_perm_needed">Hãy bật \"Cài đặt ứng dụng không xác định\" cho OriginGenie rồi quay lại để cài.</string>
    <string name="upd_failed">Tải xuống thất bại: %1$s</string>
    <string name="upd_cancel">Hủy</string>
    <string name="upd_close">Đóng</string>
    <string name="upd_no_notes">Xem ghi chú phát hành đầy đủ trên GitHub.</string>
    <string name="upd_tap_hint">Nhấn để cập nhật</string>
    <string name="gh_smooth_title">Tải SmoothOrigin</string>
    <string name="gh_smooth_sub">Đóng mở ứng dụng mượt mà cho OriginOS</string>
    <string name="engine_mode_title">Chế độ động cơ</string>
    <string name="engine_mode_orig">Chưa tối ưu (gốc)</string>
    <string name="engine_mode_opt">Đã tối ưu</string>
    <string name="engine_mode_desc_opt">Đang bật: Ultra Smooth Engine v2.0 (shader giải tích 1 pass, cắt vùng HWC, ADPF theo slot + RenderThread, pool shader, thăm dò GPU 16×16, thanh trạng thái sắc nét). Áp dụng ngay lần mở app tiếp theo.</string>
    <string name="engine_mode_desc_orig">Đang bật: Bản gốc 1.8 chưa tối ưu (shader 13-fetch, không ADPF, lookahead 18 ms cố định, ưu tiên -4, overlay phủ hết hoạt ảnh). Mở app để so sánh trực tiếp.</string>
    <string name="engine_toast_opt">Đã bật chế độ Đã tối ưu — mở app để cảm nhận</string>
    <string name="engine_toast_orig">Đã bật bản gốc Chưa tối ưu — mở app để so sánh</string>
    <string name="splash_section">Mẹo hiển thị đẹp hơn</string>
    <string name="splash_title">SplashScreen</string>
    <string name="splash_state_off">Đã tắt (Khuyên dùng) · Đồng bộ Cài đặt nhà phát triển</string>
    <string name="splash_state_on">Đang bật · Nên tắt để hiệu ứng Genie đẹp hơn</string>
    <string name="splash_note">Lưu ý: Tắt SplashScreen trong Cài đặt nhà phát triển của điện thoại để hiệu ứng mở ứng dụng Genie mượt và đẹp hơn. Công tắc này đồng bộ 2 chiều với Cài đặt nhà phát triển.</string>
    <string name="splash_open_dev">Mở Cài đặt nhà phát triển</string>
    <string name="splash_toast_off">Đã tắt SplashScreen (đã đồng bộ Cài đặt nhà phát triển)</string>
    <string name="splash_toast_on">Đã bật SplashScreen (đã đồng bộ Cài đặt nhà phát triển)</string>
    <string name="splash_toast_fail">Không thể tự đổi SplashScreen. Hãy bật mô-đun trong LSPosed (và buộc dừng launcher), cấp quyền root, hoặc tắt trong Cài đặt nhà phát triển.</string>
    <string name="splash_dev_fail">Hãy bật Cài đặt nhà phát triển trong Cài đặt &gt; Giới thiệu điện thoại trước.</string>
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
    <string name="description">Анимация «Джинн» для OriginOS 5, 6 (CN и Global) и 7</string>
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
    <string name="gh_role_port">Порт OS 5/6 и Global</string>
    <string name="gh_role_orig">Автор оригинала · OS 7</string>
    <string name="gh_orig_repo_title">Оригинальный репо (OS 7)</string>
    <string name="upd_title">Доступно обновление</string>
    <string name="upd_install">Скачать и установить</string>
    <string name="upd_install_now">Установить сейчас</string>
    <string name="upd_downloading">Загрузка… %1$d%% (%2$s / %3$s)</string>
    <string name="upd_downloading_indet">Загрузка… %1$s</string>
    <string name="upd_perm_needed">Разрешите «Установку неизвестных приложений» для OriginGenie и вернитесь.</string>
    <string name="upd_failed">Ошибка загрузки: %1$s</string>
    <string name="upd_cancel">Отмена</string>
    <string name="upd_close">Закрыть</string>
    <string name="upd_no_notes">Полный список изменений доступен на GitHub.</string>
    <string name="upd_tap_hint">Нажмите для обновления</string>
    <string name="gh_smooth_title">Скачать SmoothOrigin</string>
    <string name="gh_smooth_sub">Плавное открытие и закрытие приложений OriginOS</string>
    <string name="engine_mode_title">Режим движка</string>
    <string name="engine_mode_orig">Без оптимизации</string>
    <string name="engine_mode_opt">Оптимизировано</string>
    <string name="engine_mode_desc_opt">Активно: Ultra Smooth v2.0 (однопроходный аналитический шейдер, обрезка HWC, послотовый ADPF + RenderThread, пул шейдеров, GPU-проба 16×16, чёткая строка состояния). Применится при следующем открытии.</string>
    <string name="engine_mode_desc_orig">Активно: оригинал 1.8 без оптимизации (13-fetch шейдер, без ADPF, фикс. 18 мс lookahead, приоритет -4). Откройте приложение для сравнения.</string>
    <string name="engine_toast_opt">Включён режим «Оптимизировано» — откройте приложение</string>
    <string name="engine_toast_orig">Включён оригинал «Без оптимизации» — откройте приложение</string>
    <string name="splash_section">Совет по отображению</string>
    <string name="splash_title">SplashScreen</string>
    <string name="splash_state_off">Выкл. (рекомендуется) · Синхр. с параметрами разработчика</string>
    <string name="splash_state_on">Вкл. · Выключите для более красивой анимации Genie</string>
    <string name="splash_note">Совет: отключите SplashScreen в параметрах разработчика телефона, чтобы анимация открытия Genie выглядела чище и плавнее. Переключатель синхронизируется напрямую с параметрами разработчика.</string>
    <string name="splash_open_dev">Открыть параметры разработчика</string>
    <string name="splash_toast_off">SplashScreen отключён (синхронизировано с параметрами разработчика)</string>
    <string name="splash_toast_on">SplashScreen включён (синхронизировано с параметрами разработчика)</string>
    <string name="splash_toast_fail">Не удалось переключить SplashScreen автоматически. Включите модуль в LSPosed (и перезапустите лаунчер), выдайте root или измените вручную в параметрах разработчика.</string>
    <string name="splash_dev_fail">Сначала включите параметры разработчика в Настройках &gt; О телефоне.</string>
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
    <string name="description">适用于 OriginOS 5、6（国行及国际版）与 7 桌面的神奇效果动画</string>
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
    <string name="gh_role_port">OriginOS 5/6 及国际版移植</string>
    <string name="gh_role_orig">原作者 · OS 7</string>
    <string name="gh_orig_repo_title">原版仓库（OriginOS 7）</string>
    <string name="upd_title">发现新版本</string>
    <string name="upd_install">下载并安装</string>
    <string name="upd_install_now">立即安装</string>
    <string name="upd_downloading">正在下载… %1$d%%（%2$s / %3$s）</string>
    <string name="upd_downloading_indet">正在下载… %1$s</string>
    <string name="upd_perm_needed">请为 OriginGenie 开启“安装未知应用”权限，然后返回继续安装。</string>
    <string name="upd_failed">下载失败：%1$s</string>
    <string name="upd_cancel">取消</string>
    <string name="upd_close">关闭</string>
    <string name="upd_no_notes">请在 GitHub 查看完整更新日志。</string>
    <string name="upd_tap_hint">点击立即更新</string>
    <string name="gh_smooth_title">下载 SmoothOrigin</string>
    <string name="gh_smooth_sub">OriginOS 应用打开/关闭流畅优化模块</string>
    <string name="engine_mode_title">引擎模式</string>
    <string name="engine_mode_orig">未优化（原版）</string>
    <string name="engine_mode_opt">已优化</string>
    <string name="engine_mode_desc_opt">当前：Ultra Smooth 2.0 引擎（单遍解析着色器、HWC 紧致裁剪、按帧 ADPF + RenderThread、着色器池复用、16×16 GPU 探测与清晰状态栏交接）。下次打开应用立即生效。</string>
    <string name="engine_mode_desc_orig">当前：原版 1.8 未优化引擎（13 采样循环着色器、无 ADPF、固定 18 ms 前瞻、-4 优先级、全程覆盖层）。下次打开应用可直接对比。</string>
    <string name="engine_toast_opt">已切换至「已优化」模式 — 打开应用即可体验</string>
    <string name="engine_toast_orig">已切换至「未优化（原版）」— 打开应用即可对比</string>
    <string name="splash_section">显示优化建议</string>
    <string name="splash_title">SplashScreen</string>
    <string name="splash_state_off">已关闭（推荐）· 与开发者选项同步</string>
    <string name="splash_state_on">已开启 · 建议关闭以获得更美观的动画效果</string>
    <string name="splash_note">提示：在手机“开发者选项”中关闭 SplashScreen，可让 Genie 打开应用动画更连贯美观。此开关与开发者选项实时双向同步。</string>
    <string name="splash_open_dev">打开开发者选项</string>
    <string name="splash_toast_off">已关闭 SplashScreen（已与开发者选项同步）</string>
    <string name="splash_toast_on">已开启 SplashScreen（已与开发者选项同步）</string>
    <string name="splash_toast_fail">无法自动切换 SplashScreen。请在 LSPosed 中启用模块并重启桌面、授予 Root 权限，或在开发者选项中手动关闭。</string>
    <string name="splash_dev_fail">请先在系统设置 &gt; 关于手机中开启开发者选项。</string>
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
    <string name="description">適用於 OriginOS 5、6（陸版及國際版）與 7 桌面的神奇效果動畫</string>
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
    <string name="gh_role_port">OriginOS 5/6 與國際版移植</string>
    <string name="gh_role_orig">原作者 · OS 7</string>
    <string name="gh_orig_repo_title">原版倉庫（OriginOS 7）</string>
    <string name="upd_title">發現新版本</string>
    <string name="upd_install">下載並安裝</string>
    <string name="upd_install_now">立即安裝</string>
    <string name="upd_downloading">正在下載… %1$d%%（%2$s / %3$s）</string>
    <string name="upd_downloading_indet">正在下載… %1$s</string>
    <string name="upd_perm_needed">請為 OriginGenie 開啟「安裝未知應用程式」權限，然後返回繼續安裝。</string>
    <string name="upd_failed">下載失敗：%1$s</string>
    <string name="upd_cancel">取消</string>
    <string name="upd_close">關閉</string>
    <string name="upd_no_notes">請在 GitHub 查看完整更新日誌。</string>
    <string name="upd_tap_hint">點擊立即更新</string>
    <string name="gh_smooth_title">下載 SmoothOrigin</string>
    <string name="gh_smooth_sub">OriginOS 應用程式開啟/關閉流暢優化模組</string>
    <string name="engine_mode_title">引擎模式</string>
    <string name="engine_mode_orig">未最佳化（原版）</string>
    <string name="engine_mode_opt">已最佳化</string>
    <string name="engine_mode_desc_opt">目前：Ultra Smooth 2.0 引擎（單遍解析著色器、HWC 緊緻裁剪、按幀 ADPF + RenderThread、著色器池複用、16×16 GPU 探測與清晰狀態列交接）。下次開啟應用程式立即生效。</string>
    <string name="engine_mode_desc_orig">目前：原版 1.8 未最佳化引擎（13 取樣迴圈著色器、無 ADPF、固定 18 ms 前瞻、-4 優先級、全程覆蓋層）。下次開啟應用程式可直接對比。</string>
    <string name="engine_toast_opt">已切換至「已最佳化」模式 — 開啟應用程式即可體驗</string>
    <string name="engine_toast_orig">已切換至「未最佳化（原版）」— 開啟應用程式即可對比</string>
    <string name="splash_section">顯示最佳化建議</string>
    <string name="splash_title">SplashScreen</string>
    <string name="splash_state_off">已關閉（建議）· 與開發人員選項同步</string>
    <string name="splash_state_on">已開啟 · 建議關閉以獲得更美觀的動畫效果</string>
    <string name="splash_note">提示：在手機「開發人員選項」中關閉 SplashScreen，可讓 Genie 開啟應用程式動畫更連貫美觀。此開關與開發人員選項即時雙向同步。</string>
    <string name="splash_open_dev">開啟開發人員選項</string>
    <string name="splash_toast_off">已關閉 SplashScreen（已與開發人員選項同步）</string>
    <string name="splash_toast_on">已開啟 SplashScreen（已與開發人員選項同步）</string>
    <string name="splash_toast_fail">無法自動切換 SplashScreen。請在 LSPosed 中啟用模組並重新啟動桌面、授予 Root 權限，或在開發人員選項中手動關閉。</string>
    <string name="splash_dev_fail">請先在系統設定 &gt; 關於手機中開啟開發人員選項。</string>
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
    <public type="string" name="upd_title" id="0x7f040030" />
    <public type="string" name="upd_install" id="0x7f040031" />
    <public type="string" name="upd_install_now" id="0x7f040032" />
    <public type="string" name="upd_downloading" id="0x7f040033" />
    <public type="string" name="upd_downloading_indet" id="0x7f040034" />
    <public type="string" name="upd_perm_needed" id="0x7f040035" />
    <public type="string" name="upd_failed" id="0x7f040036" />
    <public type="string" name="upd_cancel" id="0x7f040037" />
    <public type="string" name="upd_close" id="0x7f040038" />
    <public type="string" name="upd_no_notes" id="0x7f040039" />
    <public type="string" name="upd_tap_hint" id="0x7f04003a" />
    <public type="string" name="gh_smooth_title" id="0x7f04003b" />
    <public type="string" name="gh_smooth_sub" id="0x7f04003c" />
    <public type="string" name="engine_mode_title" id="0x7f04003d" />
    <public type="string" name="engine_mode_orig" id="0x7f04003e" />
    <public type="string" name="engine_mode_opt" id="0x7f04003f" />
    <public type="string" name="engine_mode_desc_opt" id="0x7f040040" />
    <public type="string" name="engine_mode_desc_orig" id="0x7f040041" />
    <public type="string" name="engine_toast_opt" id="0x7f040042" />
    <public type="string" name="engine_toast_orig" id="0x7f040043" />
    <public type="string" name="splash_section" id="0x7f040044" />
    <public type="string" name="splash_title" id="0x7f040045" />
    <public type="string" name="splash_state_off" id="0x7f040046" />
    <public type="string" name="splash_state_on" id="0x7f040047" />
    <public type="string" name="splash_note" id="0x7f040048" />
    <public type="string" name="splash_open_dev" id="0x7f040049" />
    <public type="string" name="splash_toast_off" id="0x7f04004a" />
    <public type="string" name="splash_toast_on" id="0x7f04004b" />
    <public type="string" name="splash_toast_fail" id="0x7f04004c" />
    <public type="string" name="splash_dev_fail" id="0x7f04004d" />
</resources>"""
assert "</resources>" in pub
public_path.write_text(pub.replace("</resources>", extra_pub, 1), encoding="utf-8")

# 1i. GenieGl: the genie draws with a context of its own instead of the launcher's RenderThread.
#     Every hook falls through to the code above when GenieGl declines or has failed.
def patch_once(name, old, new):
    path = apk_dir / "smali/io/github/genie/originos" / name
    src = path.read_text(encoding="utf-8")
    assert src.count(old) == 1, f"{name}: GenieGl anchor not uniquely found: {old[:60]!r}"
    path.write_text(src.replace(old, new, 1), encoding="utf-8")


def patch_method_start(name, signature, code):
    path = apk_dir / "smali/io/github/genie/originos" / name
    src = path.read_text(encoding="utf-8")
    pattern = re.compile(r"(^\.method [^\n]*" + re.escape(signature) + r"\n(?:.*\n)*?    \.(?:locals|registers) \d+\n)",
                         flags=re.MULTILINE)
    assert len(pattern.findall(src)) == 1, f"{name}: method {signature} not uniquely found"
    path.write_text(pattern.sub(lambda m: m.group(1) + code, src, count=1), encoding="utf-8")


patch_method_start(
    "FramePool.smali",
    " draw(Lkotlin/jvm/functions/Function1;JLkotlin/jvm/functions/Function1;)Z",
    """
    invoke-static {p0, p1, p2, p3, p4}, Lio/github/genie/originos/GenieGl;->drawPool(Ljava/lang/Object;Lkotlin/jvm/functions/Function1;JLkotlin/jvm/functions/Function1;)I

    move-result v0

    if-ltz v0, :cond_genie_hwui

    return v0

    :cond_genie_hwui
""",
)
patch_method_start(
    "FramePool.smali",
    " close()V",
    """
    invoke-static {p0}, Lio/github/genie/originos/GenieGl;->poolClosed(Ljava/lang/Object;)V
""",
)
# Right after the constructor, the one place where p1 still holds the bitmap (shaderFor reuses it later)
patch_once(
    "GenieSession.smali",
    """    invoke-direct {v0, p1, v1, v2}, Landroid/graphics/BitmapShader;-><init>(Landroid/graphics/Bitmap;Landroid/graphics/Shader$TileMode;Landroid/graphics/Shader$TileMode;)V
""",
    """    invoke-direct {v0, p1, v1, v2}, Landroid/graphics/BitmapShader;-><init>(Landroid/graphics/Bitmap;Landroid/graphics/Shader$TileMode;Landroid/graphics/Shader$TileMode;)V

    invoke-static {v0, p1}, Lio/github/genie/originos/GenieGl;->noteShader(Landroid/graphics/BitmapShader;Landroid/graphics/Bitmap;)V
""",
)
patch_once(
    "FlyingIcon.smali",
    """.method public final getBackground$genie()I""",
    """.method public final getPicture$genie()Landroid/graphics/Bitmap;
    .locals 1

    iget-object v0, p0, Lio/github/genie/originos/FlyingIcon;->picture:Landroid/graphics/Bitmap;

    return-object v0
.end method

.method public final getBackground$genie()I""",
)

# 1i-2. GenieSession.end(): a close that finishes leaves the overlay with the icon up for 60 ms more,
#     but the launcher no longer reports offsets. On a page still being dragged the icon stood still
#     for that time and jerked sideways; followIcon keeps it on its page.
patch_once(
    "GenieSession.smali",
    """    invoke-virtual {p1}, Lio/github/genie/originos/FlyingIcon;->retire()V
""",
    """    invoke-virtual {p1}, Lio/github/genie/originos/FlyingIcon;->retire()V

    iget-object v4, p0, Lio/github/genie/originos/GenieSession;->overlay:Landroid/view/SurfaceControl;

    invoke-static {p1, v4}, Lio/github/genie/originos/GeniePerf;->followIcon(Ljava/lang/Object;Landroid/view/SurfaceControl;)V
""",
)

# 1j. GenieSession.vanish(): a held animation that had to go back to the stock one has already released
#     its overlay when the next animation takes over. end() checks that, vanish() did not, and the
#     exception on the presenter thread took the launcher down.
patch_once(
    "GenieSession.smali",
    """    iget-object v1, p0, Lio/github/genie/originos/GenieSession;->overlay:Landroid/view/SurfaceControl;

    const/4 v2, 0x0

    invoke-virtual {p1, v1, v2}, Landroid/view/SurfaceControl$Transaction;->reparent(Landroid/view/SurfaceControl;Landroid/view/SurfaceControl;)Landroid/view/SurfaceControl$Transaction;
""",
    """    iget-object v1, p0, Lio/github/genie/originos/GenieSession;->overlay:Landroid/view/SurfaceControl;

    invoke-virtual {v1}, Landroid/view/SurfaceControl;->isValid()Z

    move-result v2

    if-eqz v2, :genie_overlay_gone

    const/4 v2, 0x0

    invoke-virtual {p1, v1, v2}, Landroid/view/SurfaceControl$Transaction;->reparent(Landroid/view/SurfaceControl;Landroid/view/SurfaceControl;)Landroid/view/SurfaceControl$Transaction;

    :genie_overlay_gone
""",
)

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

# 3. Bump version metadata cleanly (supports CI override via APP_VERSION / APP_VERSION_CODE)
app_version = os.environ.get("APP_VERSION", "2.3.4-os56").strip()
app_version_code = os.environ.get("APP_VERSION_CODE", "20304").strip()
yml = yml_path.read_text(encoding="utf-8")
yml = re.sub(r"versionCode:\s*\d+\b", f"versionCode: {app_version_code}", yml)
yml = re.sub(r"versionName:\s*[^\s]+", f"versionName: {app_version}", yml)
yml_path.write_text(yml, encoding="utf-8")

print(f"Patched LauncherContract ({field_count} fields), AGSL shader (3 sites), FramePool, LayerCapture, GenieSession ({tx_n} tx), strings, manifest, and apktool.yml ({app_version} / {app_version_code}) successfully.")
