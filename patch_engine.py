"""The changes of OriginGenie 3.2.0 to the engine, with the swipe handling. patch_smooth.py runs this on copies of the
four classes concerned, never on the classes of 1.8 themselves. "apk_dir" is given by patch_smooth.py."""
import re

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

# 1h-2b. Route SmoothPool.draw() & close() through dedicated EGL/GLES3 GenieGl (falls back to HWUI on < 0)
fp_gl_draw_old = """    const-string v0, "with"

    invoke-static {p4, v0}, Lkotlin/jvm/internal/Intrinsics;->checkNotNullParameter(Ljava/lang/Object;Ljava/lang/String;)V

    .line 70"""
fp_gl_draw_new = """    const-string v0, "with"

    invoke-static {p4, v0}, Lkotlin/jvm/internal/Intrinsics;->checkNotNullParameter(Ljava/lang/Object;Ljava/lang/String;)V

    invoke-static {p0, p1, p2, p3, p4}, Lio/github/genie/originos/GenieGl;->drawPool(Ljava/lang/Object;Lkotlin/jvm/functions/Function1;JLkotlin/jvm/functions/Function1;)I

    move-result v0

    if-ltz v0, :cond_genie_hwui

    return v0

    :cond_genie_hwui
    .line 70"""
assert fp_src.count(fp_gl_draw_old) == 1, "FramePool.draw GenieGl anchor not uniquely found"
fp_src = fp_src.replace(fp_gl_draw_old, fp_gl_draw_new, 1)

fp_gl_close_old = """.method public final close()V
    .locals 4

    .line 117"""
fp_gl_close_new = """.method public final close()V
    .locals 4

    invoke-static {p0}, Lio/github/genie/originos/GenieGl;->poolClosed(Ljava/lang/Object;)V

    .line 117"""
assert fp_src.count(fp_gl_close_old) == 1, "FramePool.close GenieGl anchor not uniquely found"
fp_src = fp_src.replace(fp_gl_close_old, fp_gl_close_new, 1)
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

# 1h-4b. GenieSession.booked(FrameData): on 60 Hz, book preferredFrameTimeline when GPU fits budget
#        (eliminates mandatory 33.3 ms Frame 1->2 freeze & +16.7 ms delay); 90/120/144 Hz unchanged.
booked_old = re.compile(
    r"\.method private final booked\(Landroid/view/Choreographer\$FrameData;\)J[\s\S]*?^\.end method$",
    flags=re.MULTILINE,
)
booked_new = """.method private final booked(Landroid/view/Choreographer$FrameData;)J
    .locals 2

    iget-boolean v0, p0, Lio/github/genie/originos/GenieSession;->drawing:Z

    invoke-static {v0, p1}, Lio/github/genie/originos/GeniePerf;->bookedTimeline(ZLandroid/view/Choreographer$FrameData;)J

    move-result-wide v0

    return-wide v0
.end method"""
gs_src, booked_n = booked_old.subn(booked_new, gs_src)
assert booked_n == 1, f"Expected 1 GenieSession.booked replacement, got {booked_n}"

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
gs_gl_shader_old = """    invoke-direct {v0, p1, v1, v2}, Landroid/graphics/BitmapShader;-><init>(Landroid/graphics/Bitmap;Landroid/graphics/Shader$TileMode;Landroid/graphics/Shader$TileMode;)V"""
gs_gl_shader_new = """    invoke-direct {v0, p1, v1, v2}, Landroid/graphics/BitmapShader;-><init>(Landroid/graphics/Bitmap;Landroid/graphics/Shader$TileMode;Landroid/graphics/Shader$TileMode;)V

    invoke-static {v0, p1}, Lio/github/genie/originos/GenieGl;->noteShader(Landroid/graphics/BitmapShader;Landroid/graphics/Bitmap;)V"""
assert gs_src.count(gs_gl_shader_old) == 1, "GenieSession.shaderFor GenieGl noteShader anchor not uniquely found"
gs_src = gs_src.replace(gs_gl_shader_old, gs_gl_shader_new, 1)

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
    .locals 3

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

    iget-object v2, p0, Lio/github/genie/originos/GenieSession;->icon:Lio/github/genie/originos/FlyingIcon;

    invoke-static {v1, v2, p1, p2}, Lio/github/genie/originos/SidewaysShift;->shift(Landroid/view/SurfaceControl;Ljava/lang/Object;FF)V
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

# GenieSession.end(): a close that finishes leaves the picture with the icon up for 60 ms more, but the
# launcher no longer reports offsets. On a page still being dragged the icon stood still for that time
# and jerked sideways; SidewaysShift.follow keeps it on its page.
gs_retire_old = """    invoke-virtual {p1}, Lio/github/genie/originos/FlyingIcon;->retire()V
"""
gs_retire_new = """    invoke-virtual {p1}, Lio/github/genie/originos/FlyingIcon;->retire()V

    iget-object v4, p0, Lio/github/genie/originos/GenieSession;->overlay:Landroid/view/SurfaceControl;

    invoke-static {p1, v4}, Lio/github/genie/originos/SidewaysShift;->follow(Ljava/lang/Object;Landroid/view/SurfaceControl;)V
"""
assert gs_src.count(gs_retire_old) == 1, "GenieSession.end retire anchor not uniquely found"
gs_src = gs_src.replace(gs_retire_old, gs_retire_new, 1)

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
