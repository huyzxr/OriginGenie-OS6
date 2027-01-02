#!/usr/bin/env python3
"""Compares a built APK with the original OriginGenie 1.8.

Usage: verify_engine_unchanged.py ORIGINAL_DECODED BUILT_DECODED   (folders made by "apktool d")

The port may only add its own classes and touch the methods listed in ALLOWED. Everything that
draws, times or captures the animation in the "Unoptimized" mode has to be the same as in 1.8,
instruction for instruction. The "Optimized" mode has classes of its own (Smooth*, GeniePerf,
GenieGl), and no class of 1.8 may use them.
"""
import re
import sys
from pathlib import Path

PKG = "io/github/genie/originos/"

# Classes the port adds.
ADDED = ("Os5Contract", "Os6Contract", "AppLocale", "ForceStopLauncher", "SplashScreenToggle",
         "AuthorGitHub", "InAppUpdater", "UpdateFileProvider", "EngineSwitch", "EngineModeToggle")

# The optimized engine. Only the classes of the port and the calls in OPTIMIZED_USERS may know it.
OPTIMIZED = ("GeniePerf", "GenieGl", "SidewaysShift", "SmoothController", "SmoothSession", "SmoothPool", "SmoothCapture")
OPTIMIZED_USERS = {
    # Gets it ready when the launcher starts, if it is the chosen one.
    "HomePicture": ["GeniePerf;->init(Landroid/content/Context;)V"],
}

# Methods of 1.8 the port changes.
#   added     all instructions of 1.8 are still there, in the same order; the port put some in between
#   replaced  the port replaced some instructions (the fixed launcher package name)
#   new       1.8 does not have this method
SPRINGS = ("<init>(L" + PKG + "LauncherContract;Ljava/lang/Class;Ljava/lang/Class;"
           + "Ljava/lang/reflect/Field;" * 6 + "Ljava/util/List;)V")
ALLOWED = {
    # Both launcher packages instead of only com.bbk.launcher2.
    "HookEntry": {
        "handleLoadPackage(Lde/robv/android/xposed/callbacks/XC_LoadPackage$LoadPackageParam;)V": "replaced",
        # Shows the settings to EngineSwitch.
        "install$lambda$0(Lde/robv/android/xposed/XSharedPreferences;)L" + PKG + "Config;": "added",
    },
    # The optimized engine draws the icon itself and asks for its parts.
    "FlyingIcon": {
        "getBackground$genie()I": "new",
        "getPicture$genie()Landroid/graphics/Bitmap;": "new",
        "prepareShader$genie(FFF)Landroid/graphics/BitmapShader;": "new",
    },
    "HomeStore": {
        "call(Ljava/lang/String;Ljava/lang/String;Landroid/os/Bundle;)Landroid/os/Bundle;": "replaced",
    },
    "HomeStore$Companion": {"ask(Landroid/content/Context;)V": "replaced"},
    # The names inside the launchers of OriginOS 5 and 6.
    "LauncherContract": {
        "<init>(Ljava/lang/ClassLoader;)V": "added",
        "delayIcon(Ljava/lang/Object;)Lkotlin/jvm/functions/Function0;": "added",
        "delayReversalIcon(Ljava/lang/Object;)V": "added",
        "flyingIcon()L" + PKG + "FlyingIcon;": "added",
        "holdIcon(Ljava/lang/Object;)Lkotlin/jvm/functions/Function0;": "added",
        "isIconScene(Ljava/lang/Object;)Z": "added",
        "launch(Ljava/lang/Object;F)L" + PKG + "LauncherContract$Launch;": "added",
        "launcherSurface()Landroid/view/SurfaceControl;": "added",
        "pace$scale(Ljava/util/ArrayList;Ljava/lang/reflect/Field;Ljava/lang/Object;F)V": "added",
        "pace(Ljava/lang/Object;F)Lkotlin/jvm/functions/Function0;": "added",
        "reversalLeg(Ljava/lang/Object;)L" + PKG + "LegSpec;": "added",
        "spring(Ljava/lang/Object;)L" + PKG + "SpringSpec;": "added",
        "window(Ljava/lang/Object;)L" + PKG + "LauncherContract$Window;": "added",
    },
    "LauncherContract$Springs": {SPRINGS: "new"},
    # Does not touch a surface that is already released (crash of the launcher).
    "GenieSession": {"vanish(Landroid/view/SurfaceControl$Transaction;)V": "added"},
    # Settings screen.
    "HomePicture": {"register(Landroid/content/Context;)V": "added"},
    "SettingsActivity": {
        "attachBaseContext(Landroid/content/Context;)V": "new",
        "content()Landroid/view/View;": "replaced",
        "onDestroy()V": "new",
        "onStart()V": "added",
        "onStop()V": "added",
    },
}

LABEL = re.compile(r"(:[a-z_]+)_[0-9a-f]+\b")


def classes(root: Path) -> dict:
    found = {}
    for folder in sorted(root.glob("smali*")):
        for path in folder.rglob("*.smali"):
            found[path.relative_to(folder).as_posix()] = path
    return found


def parts(path: Path) -> tuple:
    """Splits a class into its head (declaration, fields, annotations) and its methods."""
    head, methods, name, body = [], {}, None, []
    source = path.read_text(encoding="utf-8")
    if path.name.startswith("HookEntry"):
        # The hooks talk to EngineSwitch, which has the methods of GenieController and passes them on.
        source = source.replace("L" + PKG + "EngineSwitch", "L" + PKG + "GenieController")
        source = source.replace("GenieController;->read(", "EngineSwitch;->read(")
    for line in source.splitlines():
        text = line.strip()
        if name is None and text.startswith(".method "):
            name, body = text.split(" ")[-1], [text]
        elif name is not None:
            # Line numbers and empty lines are no instructions.
            if text and not text.startswith(".line "):
                body.append(text)
            if text == ".end method":
                methods[name], name = body, None
        elif text and not text.startswith("#"):
            head.append(text)
    return head, methods


def kinds(simple: str, old: Path, new: Path) -> dict:
    """Returns how each method differs; an empty dict means the class is the same."""
    old_head, old_methods = parts(old)
    new_head, new_methods = parts(new)
    if simple == "LauncherContract":
        # The port fills these fields itself, so they are no longer "private final".
        old_head = [line.replace(".field private final ", ".field ") for line in old_head]
    found = {}
    if old_head != new_head:
        found["(fields)"] = "replaced"
    for name in old_methods:
        if name not in new_methods:
            found[name] = "removed"
        elif old_methods[name] != new_methods[name]:
            # apktool numbers the jump labels again when the port puts a jump in between.
            rest = iter([LABEL.sub(r"\1", line) for line in new_methods[name]])
            kept = all(LABEL.sub(r"\1", line) in rest for line in old_methods[name]
                       if not line.startswith(".locals "))
            found[name] = "added" if kept else "replaced"
    for name in new_methods:
        if name not in old_methods:
            found[name] = "new"
    return found


def main(original: Path, built: Path) -> int:
    old, new = classes(original), classes(built)
    errors, changed = [], []
    same = 0

    if not old or not new:
        print("ERROR: no classes found")
        return 1
    for name in sorted(set(old) - set(new)):
        errors.append(f"class of 1.8 is missing: {name}")
    for name in sorted(set(new) - set(old)):
        simple = name[len(PKG):-len(".smali")] if name.startswith(PKG) else ""
        if re.split(r"[$-]", simple)[0] not in ADDED + OPTIMIZED:
            errors.append(f"unexpected new class: {name}")
    for name in sorted(set(old) & set(new)):
        text = new[name].read_text(encoding="utf-8")
        used = re.findall("L" + PKG + "((?:" + "|".join(OPTIMIZED) + r")[;$].*)", text)
        simple = name[len(PKG):-len(".smali")] if name.startswith(PKG) else name
        if used != OPTIMIZED_USERS.get(simple, []):
            errors.append(f"{simple} uses the optimized engine: {used}")

    for name in sorted(set(old) & set(new)):
        simple = name[len(PKG):-len(".smali")] if name.startswith(PKG) else name
        found = kinds(simple, old[name], new[name])
        allowed = ALLOWED.get(simple, {})
        for method in sorted(set(found) | set(allowed)):
            if found.get(method) != allowed.get(method):
                errors.append(f"{simple} {method}: {found.get(method, 'unchanged')}, "
                              f"expected {allowed.get(method, 'unchanged')}")
        if found:
            changed.append(simple)
        else:
            same += 1

    for line in errors:
        print("ERROR:", line)
    print(f"{same} classes of 1.8 unchanged, {len(changed)} changed: {', '.join(changed)}")
    if errors:
        return 1
    print("ENGINE UNCHANGED: the \"Unoptimized\" animation is the one of OriginGenie 1.8")
    return 0


if __name__ == "__main__":
    sys.exit(main(Path(sys.argv[1]), Path(sys.argv[2])))
