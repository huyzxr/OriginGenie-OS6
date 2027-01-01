"""Makes the engine of the "Optimized" mode: changed copies of four classes of OriginGenie 1.8.

    GenieController -> SmoothController        FramePool    -> SmoothPool
    GenieSession    -> SmoothSession           LayerCapture -> SmoothCapture

The copies are made from the untouched classes, patched under their old names by patch_engine.py, renamed
and written next to the originals. The originals serve the "Unoptimized" mode and are never written to, so
every later change to the animation belongs in patch_engine.py (or in GeniePerf / SidewaysShift, which the copies call).
"""
import re
import runpy
import shutil
import tempfile
from pathlib import Path

RENAMED = {
    "GenieController": "SmoothController",
    "GenieSession": "SmoothSession",
    "FramePool": "SmoothPool",
    "LayerCapture": "SmoothCapture",
}


def make(original_apk_dir):
    package = "smali/io/github/genie/originos"
    source = Path(original_apk_dir) / package
    names = [p for p in sorted(source.glob("*.smali")) if re.split(r"[$.-]", p.name)[0] in RENAMED]
    assert len(names) == 56, f"found {len(names)} engine classes in 1.8 instead of 56"
    with tempfile.TemporaryDirectory() as folder:
        work = Path(folder) / package
        work.mkdir(parents=True)
        for path in names:
            shutil.copy(path, work / path.name)
        runpy.run_path(str(Path(__file__).with_name("patch_engine.py")),
                       init_globals={"apk_dir": Path(folder)})
        guard_vanish(Path(folder))
        pattern = re.compile(r"(Lio/github/genie/originos/)(" + "|".join(RENAMED) + r")(?=[;$])")
        for path in names:
            first = re.split(r"[$.-]", path.name)[0]
            text = pattern.sub(lambda m: m.group(1) + RENAMED[m.group(2)],
                               (work / path.name).read_text(encoding="utf-8"))
            (source / (RENAMED[first] + path.name[len(first):])).write_text(text, encoding="utf-8")
    print(f"Made the optimized engine from {len(names)} classes of 1.8")


def guard_vanish(apk_dir):
    """The one crash fix of the port, as in the classes of 1.8: a released overlay is left alone."""
    path = apk_dir / "smali/io/github/genie/originos/GenieSession.smali"
    source = path.read_text(encoding="utf-8")
    old = """    iget-object v1, p0, Lio/github/genie/originos/GenieSession;->overlay:Landroid/view/SurfaceControl;

    const/4 v2, 0x0

    invoke-virtual {p1, v1, v2}, Landroid/view/SurfaceControl$Transaction;->reparent(Landroid/view/SurfaceControl;Landroid/view/SurfaceControl;)Landroid/view/SurfaceControl$Transaction;
"""
    new = """    iget-object v1, p0, Lio/github/genie/originos/GenieSession;->overlay:Landroid/view/SurfaceControl;

    invoke-virtual {v1}, Landroid/view/SurfaceControl;->isValid()Z

    move-result v2

    if-eqz v2, :genie_overlay_gone

    const/4 v2, 0x0

    invoke-virtual {p1, v1, v2}, Landroid/view/SurfaceControl$Transaction;->reparent(Landroid/view/SurfaceControl;Landroid/view/SurfaceControl;)Landroid/view/SurfaceControl$Transaction;

    :genie_overlay_gone
"""
    assert source.count(old) == 1, "GenieSession.vanish anchor not uniquely found"
    path.write_text(source.replace(old, new, 1), encoding="utf-8")
