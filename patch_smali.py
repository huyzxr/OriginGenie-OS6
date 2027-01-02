#!/usr/bin/env python3
"""Ports OriginGenie 1.8, made for the OriginOS 7 launcher, to OriginOS 5, OriginOS 6 and Global OriginOS 6.

The settings screen offers two engines. "Unoptimized" is the animation of 1.8, and nothing here changes how
that one is captured, drawn, timed or shown. "Optimized" is a changed copy of
it that patch_smooth.py makes from patch_engine.py.

  1. launcher     LauncherContract asks Os6Contract / Os5Contract for the launcher's classes first and only
                  goes on with its own OriginOS 7 names when neither fits; the hooks also load in the
                  Global launcher.
  2. crash guard  one missing check in GenieSession.vanish().
  3. settings     language switch, SplashScreen tip, force stop button, GitHub card and the translations.
  4. two engines  EngineSwitch between the hooks and the two engines, the two buttons in the settings.
  5. version

test/verify_engine_unchanged.py compares the result with 1.8 and fails when anything else differs.
"""
import os
import pathlib
import re
import shutil
import sys

import patch_smooth

apk_dir = pathlib.Path(sys.argv[1])
here = pathlib.Path(__file__).resolve().parent
smali = apk_dir / "smali/io/github/genie/originos"


def replace_once(path, old, new):
    """Every anchor must be there exactly once, otherwise this is not the 1.8 the patches were written for."""
    src = path.read_text(encoding="utf-8")
    assert src.count(old) == 1, f"{path.name}: found {src.count(old)} times instead of once: {old.strip()[:80]!r}"
    path.write_text(src.replace(old, new, 1), encoding="utf-8")


def append(path, code):
    path.write_text(path.read_text(encoding="utf-8") + code, encoding="utf-8")


# The copies for "Optimized" are made first, from the untouched classes of 1.8.
patch_smooth.make(apk_dir)


# ---- 1. launcher ----------------------------------------------------------------------------------------

contract = smali / "LauncherContract.smali"

# 1a. The fields are filled by Os6Contract / Os5Contract instead of the constructor, so they can't be final.
src, relaxed = re.subn(r"^\.field private final ([A-Za-z0-9_]+:)", r".field \1",
                       contract.read_text(encoding="utf-8"), flags=re.MULTILINE)
assert relaxed == 53, f"LauncherContract has {relaxed} final fields instead of 53"
contract.write_text(src, encoding="utf-8")

# 1b. Constructor: ask the resolvers first, they answer false on OriginOS 7.
anchor = "    iput-object v5, v1, Lio/github/genie/originos/LauncherContract;->transactionType:Ljava/lang/Class;\n"
replace_once(contract, anchor, anchor + """
    iget-object v6, v1, Lio/github/genie/originos/LauncherContract;->loader:Ljava/lang/ClassLoader;

    invoke-static {v1, v6}, Lio/github/genie/originos/Os6Contract;->resolve(Lio/github/genie/originos/LauncherContract;Ljava/lang/ClassLoader;)Z

    move-result v6

    if-eqz v6, :os7_contract

    return-void

    :os7_contract
""")

# 1c. pace(): OriginOS 6 springs have no duration fields, there is nothing to scale then.
anchor = """            "F)V"
        }
    .end annotation

    .line 198
"""
replace_once(contract, anchor, anchor.replace("    .line 198\n", """    if-nez p1, :field_present

    return-void

    :field_present
    .line 198
"""))

# 1d. spring(): OriginOS 6 springs have no model field, they are always the physical kind (model 0).
replace_once(contract, """    iget-object v0, p0, Lio/github/genie/originos/LauncherContract;->valueModel:Ljava/lang/reflect/Field;

    invoke-virtual {v0, p1}, Ljava/lang/reflect/Field;->getInt(Ljava/lang/Object;)I

    move-result v0

    if-nez v0, :cond_0

    new-instance v1, Lio/github/genie/originos/SpringSpec;""", """    iget-object v0, p0, Lio/github/genie/originos/LauncherContract;->valueModel:Ljava/lang/reflect/Field;

    if-eqz v0, :physical_spring

    invoke-virtual {v0, p1}, Ljava/lang/reflect/Field;->getInt(Ljava/lang/Object;)I

    move-result v0

    if-nez v0, :cond_0

    :physical_spring
    new-instance v1, Lio/github/genie/originos/SpringSpec;""")

# 1e. OriginOS 5 describes an animation with flat fields and a float array instead of the objects of
#     OriginOS 6 and 7, so the methods that read or change them go through Os5Contract there.
L = "Lio/github/genie/originos/"
OBJECT = "Ljava/lang/Object;"
FUNCTION = "Lkotlin/jvm/functions/Function0;"
OS5_METHODS = [
    # name, parameter types, return type
    ("delayIcon", [OBJECT], FUNCTION),
    ("delayReversalIcon", [OBJECT], "V"),
    ("flyingIcon", [], L + "FlyingIcon;"),
    ("holdIcon", [OBJECT], FUNCTION),
    ("isIconScene", [OBJECT], "Z"),
    ("launch", [OBJECT, "F"], L + "LauncherContract$Launch;"),
    ("launcherSurface", [], "Landroid/view/SurfaceControl;"),
    ("pace", [OBJECT, "F"], FUNCTION),
    ("reversalLeg", [OBJECT], L + "LegSpec;"),
    ("window", [OBJECT], L + "LauncherContract$Window;"),
]
src = contract.read_text(encoding="utf-8")
for name, params, returns in OS5_METHODS:
    head = re.compile(r"\.method public final " + re.escape(f"{name}({''.join(params)}){returns}")
                      + r"\n    \.locals \d+\n(?:    \.annotation[\s\S]*?    \.end annotation\n)?")
    found = list(head.finditer(src))
    assert len(found) == 1, f"LauncherContract.{name} found {len(found)} times instead of once"
    registers = ", ".join(f"p{i}" for i in range(len(params) + 1))
    give_back = {
        "V": "return-void",
        "Z": "move-result v0\n\n    return v0",
    }.get(returns, "move-result-object v0\n\n    return-object v0")
    guard = f"""
    invoke-static {{p0}}, {L}Os5Contract;->isActive({L}LauncherContract;)Z

    move-result v0

    if-eqz v0, :not_os5

    invoke-static {{{registers}}}, {L}Os5Contract;->{name}({L}LauncherContract;{''.join(params)}){returns}

    {give_back}

    :not_os5
"""
    src = src[:found[0].end()] + guard + src[found[0].end():]
contract.write_text(src, encoding="utf-8")

# 1f. LauncherContract.Springs gets a constructor that takes the fields the resolvers have found.
SPRINGS = L + "LauncherContract$Springs;"
CLASS, FIELD = "Ljava/lang/Class;", "Ljava/lang/reflect/Field;"
bound = [("owner", CLASS), ("rects", CLASS), ("rect", FIELD), ("alpha", FIELD), ("radius", FIELD),
         ("from", FIELD), ("to", FIELD), ("iconStart", FIELD), ("springs", "Ljava/util/List;")]
append(smali / "LauncherContract$Springs.smali", f"""
.method constructor <init>({L}LauncherContract;{''.join(t for _, t in bound)})V
    .locals 0

    iput-object p1, p0, {SPRINGS}->this$0:{L}LauncherContract;

    invoke-direct {{p0}}, Ljava/lang/Object;-><init>()V
""" + "".join(f"""
    iput-object p{i}, p0, {SPRINGS}->{name}:{kind}
""" for i, (name, kind) in enumerate(bound, start=2)) + """
    return-void
.end method
""")

# 1g. The launcher is com.bbk.launcher2 in China and com.android.launcher3 on Global phones.
replace_once(smali / "HookEntry.smali", """    const-string v2, "com.bbk.launcher2"

    invoke-static {v1, v2}, Lkotlin/jvm/internal/Intrinsics;->areEqual(Ljava/lang/Object;Ljava/lang/Object;)Z

    move-result v1

    if-eqz v1, :cond_2

    iget-object v1, p1, Lde/robv/android/xposed/callbacks/XC_LoadPackage$LoadPackageParam;->processName:Ljava/lang/String;

    invoke-static {v1, v2}, Lkotlin/jvm/internal/Intrinsics;->areEqual(Ljava/lang/Object;Ljava/lang/Object;)Z

    move-result v1
""", """    iget-object v2, p1, Lde/robv/android/xposed/callbacks/XC_LoadPackage$LoadPackageParam;->processName:Ljava/lang/String;

    invoke-static {v1, v2}, Lio/github/genie/originos/Os6Contract;->isSupportedLauncher(Ljava/lang/String;Ljava/lang/String;)Z

    move-result v1
""")
replace_once(smali / "HomeStore.smali", """    const-string v0, "com.bbk.launcher2"

    invoke-static {p1, v0}, Lkotlin/jvm/internal/Intrinsics;->areEqual(Ljava/lang/Object;Ljava/lang/Object;)Z
""", """    invoke-static {p1}, Lio/github/genie/originos/Os6Contract;->isLauncherPackage(Ljava/lang/String;)Z
""")
replace_once(smali / "HomeStore$Companion.smali", """    new-instance p0, Landroid/content/Intent;

    const-string v0, "io.github.genie.originos.HOME"

    invoke-direct {p0, v0}, Landroid/content/Intent;-><init>(Ljava/lang/String;)V

    const-string v0, "com.bbk.launcher2"

    invoke-virtual {p0, v0}, Landroid/content/Intent;->setPackage(Ljava/lang/String;)Landroid/content/Intent;

    move-result-object p0

    invoke-virtual {p1, p0}, Landroid/content/Context;->sendBroadcast(Landroid/content/Intent;)V
""", """    invoke-static {p1}, Lio/github/genie/originos/Os6Contract;->askHome(Landroid/content/Context;)V
""")
replace_once(apk_dir / "res/values/arrays.xml", "        <item>com.bbk.launcher2</item>\n",
             "        <item>com.bbk.launcher2</item>\n        <item>com.android.launcher3</item>\n")


# ---- 2. crash guard -------------------------------------------------------------------------------------

# A held animation that had to fall back to the stock one has already released its overlay when the next
# animation takes over. GenieSession.end() checks that, vanish() does not, and the exception ends the launcher.
replace_once(smali / "GenieSession.smali", """    iget-object v1, p0, Lio/github/genie/originos/GenieSession;->overlay:Landroid/view/SurfaceControl;

    const/4 v2, 0x0

    invoke-virtual {p1, v1, v2}, Landroid/view/SurfaceControl$Transaction;->reparent(Landroid/view/SurfaceControl;Landroid/view/SurfaceControl;)Landroid/view/SurfaceControl$Transaction;
""", """    iget-object v1, p0, Lio/github/genie/originos/GenieSession;->overlay:Landroid/view/SurfaceControl;

    invoke-virtual {v1}, Landroid/view/SurfaceControl;->isValid()Z

    move-result v2

    if-eqz v2, :overlay_gone

    const/4 v2, 0x0

    invoke-virtual {p1, v1, v2}, Landroid/view/SurfaceControl$Transaction;->reparent(Landroid/view/SurfaceControl;Landroid/view/SurfaceControl;)Landroid/view/SurfaceControl$Transaction;

    :overlay_gone
""")


# ---- 3. settings ----------------------------------------------------------------------------------------

settings = smali / "SettingsActivity.smali"
ADD_VIEW = "Landroid/widget/LinearLayout;->addView(Landroid/view/View;)V"

# 3a. Header: the title with the language switch next to it.
replace_once(settings, f"""    check-cast v1, Landroid/view/View;

    invoke-virtual {{v7, v1}}, {ADD_VIEW}

    .line 112
""", """    check-cast v1, Landroid/view/View;

    invoke-static {v7, v1}, Lio/github/genie/originos/AppLocale;->addHeader(Landroid/widget/LinearLayout;Landroid/view/View;)V

    .line 112
""")

# 3b. SplashScreen tip below the main switch, force stop button and GitHub card at the end.
replace_once(settings, f"""    .line 123
    check-cast v1, Landroid/view/View;

    invoke-virtual {{v13, v1}}, {ADD_VIEW}
""", f"""    .line 123
    check-cast v1, Landroid/view/View;

    invoke-virtual {{v13, v1}}, {ADD_VIEW}

    invoke-static {{v13}}, Lio/github/genie/originos/SplashScreenToggle;->attach(Landroid/widget/LinearLayout;)V
""")
replace_once(settings, f"""    invoke-virtual {{v13, v1}}, {ADD_VIEW}

    .line 147
""", f"""    invoke-virtual {{v13, v1}}, {ADD_VIEW}

    invoke-static {{v13}}, Lio/github/genie/originos/ForceStopLauncher;->attach(Landroid/widget/LinearLayout;)V

    invoke-static {{v13}}, Lio/github/genie/originos/AuthorGitHub;->attach(Landroid/widget/LinearLayout;)V

    .line 147
""")

# 3c. Lifecycle of these parts.
replace_once(settings, """    invoke-virtual {v0, p0}, Lio/github/genie/originos/HomeStore$Companion;->ask(Landroid/content/Context;)V

    return-void
""", """    invoke-virtual {v0, p0}, Lio/github/genie/originos/HomeStore$Companion;->ask(Landroid/content/Context;)V

    check-cast p0, Landroid/app/Activity;

    invoke-static {p0}, Lio/github/genie/originos/AuthorGitHub;->onStart(Landroid/app/Activity;)V

    invoke-static {p0}, Lio/github/genie/originos/SplashScreenToggle;->onStart(Landroid/app/Activity;)V

    return-void
""")
replace_once(settings, """    .line 60
    invoke-super {p0}, Landroid/app/Activity;->onStop()V
""", """    .line 60
    invoke-static {p0}, Lio/github/genie/originos/AuthorGitHub;->onStop(Landroid/app/Activity;)V

    invoke-static {p0}, Lio/github/genie/originos/SplashScreenToggle;->onStop(Landroid/app/Activity;)V

    invoke-super {p0}, Landroid/app/Activity;->onStop()V
""")
src = settings.read_text(encoding="utf-8")
assert " attachBaseContext(" not in src and " onDestroy()V" not in src.replace("->onDestroy()V", "")
append(settings, """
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
""")

# 3d. The launcher answers the force stop button and the SplashScreen switch, so neither needs root.
replace_once(smali / "HomePicture.smali", """    invoke-virtual {p1, v0, p0, v1}, Landroid/content/Context;->registerReceiver(Landroid/content/BroadcastReceiver;Landroid/content/IntentFilter;I)Landroid/content/Intent;

    return-void
""", """    invoke-virtual {p1, v0, p0, v1}, Landroid/content/Context;->registerReceiver(Landroid/content/BroadcastReceiver;Landroid/content/IntentFilter;I)Landroid/content/Intent;

    invoke-static {p1}, Lio/github/genie/originos/ForceStopLauncher;->registerReceiver(Landroid/content/Context;)V

    invoke-static {p1}, Lio/github/genie/originos/SplashScreenToggle;->registerReceiver(Landroid/content/Context;)V

    invoke-static {p1}, Lio/github/genie/originos/GeniePerf;->init(Landroid/content/Context;)V

    return-void
""")

# 3e. Manifest: visibility of both launchers, and what the in-app updater needs.
manifest = apk_dir / "AndroidManifest.xml"
replace_once(manifest, "    </queries>\n", """        <package android:name="com.bbk.launcher2"/>
        <package android:name="com.android.launcher3"/>
    </queries>
    <uses-permission android:name="android.permission.INTERNET"/>
    <uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES"/>
""")
replace_once(manifest, "    </application>\n", """        <provider android:authorities="io.github.genie.originos.updateprovider" android:exported="false" android:grantUriPermissions="true" android:name="io.github.genie.originos.UpdateFileProvider"/>
    </application>
""")

# 3f. Texts. The Java classes use the ids below as constants, so the order in port_strings.xml matters.
FIRST_ID = 0x7f040017
shutil.copytree(here / "res", apk_dir / "res", dirs_exist_ok=True)
names = re.findall(r'<string name="(\w+)">', (here / "res/values/port_strings.xml").read_text(encoding="utf-8"))
assert len(names) == len(set(names)) == 55
replace_once(apk_dir / "res/values/public.xml", "</resources>", "".join(
    f'    <public type="string" name="{name}" id="{FIRST_ID + i:#010x}" />\n' for i, name in enumerate(names)
) + "</resources>")
replace_once(apk_dir / "res/values/strings.xml", "Genie app open/close animation for the OriginOS 7 launcher",
             "Genie app open/close animation for OriginOS 5, 6 (CN &amp; Global) &amp; 7")

# 3g. Debian's aapt2 2.19 wants a colour resource where 1.8 has a plain value. It is the same colour.
for folder, colour in (("values", "#f2f2f2"), ("values-night", "#000000")):
    replace_once(apk_dir / "res" / folder / "styles.xml",
                 f'<item name="android:windowBackground">{colour}</item>',
                 '<item name="android:windowBackground">@color/window_bg</item>')
    (apk_dir / "res" / folder / "colors.xml").write_text(
        f'<?xml version="1.0" encoding="utf-8"?>\n<resources>\n    <color name="window_bg">{colour}</color>\n</resources>\n',
        encoding="utf-8")


# ---- 4. two engines -------------------------------------------------------------------------------------

# 4a. HookEntry talks to EngineSwitch instead of GenieController. It has the same methods, so only the name
#     changes, and every time the settings are read they are also shown to EngineSwitch.
hooks = [path for path in sorted(smali.glob("HookEntry*.smali"))
         if "GenieController" in path.read_text(encoding="utf-8")]
assert len(hooks) == 13, f"{len(hooks)} hook classes use GenieController instead of 13"
for path in hooks:
    path.write_text(path.read_text(encoding="utf-8").replace(
        "Lio/github/genie/originos/GenieController", "Lio/github/genie/originos/EngineSwitch"), encoding="utf-8")
replace_once(smali / "HookEntry.smali", """    check-cast p0, Landroid/content/SharedPreferences;

    invoke-virtual {v0, p0}, Lio/github/genie/originos/Config$Companion;->active(""", """    check-cast p0, Landroid/content/SharedPreferences;

    invoke-static {p0}, Lio/github/genie/originos/EngineSwitch;->read(Landroid/content/SharedPreferences;)V

    invoke-virtual {v0, p0}, Lio/github/genie/originos/Config$Companion;->active(""")

# 4b. The two buttons, right below the main switch.
replace_once(settings, """    invoke-static {v13}, Lio/github/genie/originos/SplashScreenToggle;->attach(Landroid/widget/LinearLayout;)V
""", """    invoke-static {v13}, Lio/github/genie/originos/EngineModeToggle;->attach(Landroid/widget/LinearLayout;)V

    invoke-static {v13}, Lio/github/genie/originos/SplashScreenToggle;->attach(Landroid/widget/LinearLayout;)V
""")


# 4c. The optimized engine draws the icon itself. These are new methods; those of 1.8 stay as they are.
append(smali / "FlyingIcon.smali", """

.method public final getPicture$genie()Landroid/graphics/Bitmap;
    .locals 1

    iget-object v0, p0, Lio/github/genie/originos/FlyingIcon;->picture:Landroid/graphics/Bitmap;

    return-object v0
.end method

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
""")


# ---- 5. version -----------------------------------------------------------------------------------------

version, version_code = os.environ["APP_VERSION"], os.environ["APP_VERSION_CODE"]
assert version_code.isdigit()
replace_once(apk_dir / "apktool.yml", "  versionCode: 9\n  versionName: 1.8\n",
             f"  versionCode: {version_code}\n  versionName: {version}\n")

print(f"Ported OriginGenie 1.8 as {version} ({version_code})")
