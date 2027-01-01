package io.github.genie.originos;

import android.os.Looper;
import android.view.AttachedSurfaceControl;
import android.view.SurfaceControl;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * The home screen moves sideways below a closing app, in the "Optimized" mode. The way of 3.1.0:
 *
 * <ul>
 * <li>The picture is moved in the very frame in which the launcher draws its page at the new place. On its own
 * the transaction reaches the screen before that page, and the genie jerks against the icons.</li>
 * <li>A finished closing stays up for a moment until the real icon has taken over. The launcher reports no
 * offsets any more then, so the picture follows the pages itself. It stood still, and the icon jerked.</li>
 * </ul>
 */
public final class SidewaysShift {

    /** Longer than the 60 ms the picture of a finished closing stays up. */
    private static final long FOLLOW_MS = 200L;

    private static final Map<SurfaceControl, Offset> offsets =
            Collections.synchronizedMap(new WeakHashMap<SurfaceControl, Offset>());

    /** The last offset the launcher reported for one picture, and where its pages were then. */
    private static final class Offset {
        float x;
        float y;
        int scroll;
    }

    private SidewaysShift() {
    }

    /** Called by the launcher, on its main thread, while it scrolls its pages. */
    public static void shift(SurfaceControl overlay, Object icon, float x, float y) {
        if (!GeniePerf.isOptimized()) {
            GeniePerf.applyShift(overlay, x, y);
            return;
        }
        if (overlay == null || !Float.isFinite(x) || !Float.isFinite(y)) return;
        try {
            if (!overlay.isValid()) return;
            Offset offset = offsets.get(overlay);
            if (offset == null) {
                if (x == 0f && y == 0f) return;
                offset = new Offset();
                offsets.put(overlay, offset);
            } else if (x == offset.x && y == offset.y) {
                return;
            }
            offset.x = x;
            offset.y = y;
            View view = view(icon);
            ViewGroup pages = Pages.find(view);
            if (pages != null) {
                offset.scroll = pages.getScrollX();
                // Should this have come between two frames, there has to be one to go with
                pages.invalidate();
            }
            move(overlay, view, x, y);
        } catch (Throwable t) {
            Log.INSTANCE.e("Picture not moved", t);
        }
    }

    /** A closing has finished and its picture stays up: keeps the icon on its page. */
    public static void follow(Object icon, SurfaceControl overlay) {
        if (!GeniePerf.isOptimized() || overlay == null) return;
        // Only one that has been moved: an icon in the dock never is, and must not go with the pages
        Offset offset = offsets.get(overlay);
        if (offset == null) return;
        View view = view(icon);
        if (view == null) return;
        view.post(() -> {
            try {
                ViewGroup pages = Pages.find(view);
                if (pages == null) return;
                ViewTreeObserver observer = pages.getViewTreeObserver();
                ViewTreeObserver.OnPreDrawListener follow = () -> {
                    try {
                        if (overlay.isValid()) {
                            move(overlay, view, offset.x - (pages.getScrollX() - offset.scroll), offset.y);
                        }
                    } catch (Throwable t) {
                        Log.INSTANCE.e("Picture not moved", t);
                    }
                    return true;
                };
                observer.addOnPreDrawListener(follow);
                view.postDelayed(() -> {
                    ViewTreeObserver now = observer.isAlive() ? observer : pages.getViewTreeObserver();
                    now.removeOnPreDrawListener(follow);
                }, FOLLOW_MS);
            } catch (Throwable t) {
                Log.INSTANCE.e("Finished icon does not follow the page", t);
            }
        });
    }

    private static void move(SurfaceControl overlay, View view, float x, float y) {
        SurfaceControl.Transaction t = new SurfaceControl.Transaction().setPosition(overlay, x, y);
        AttachedSurfaceControl window = view == null || !Looper.getMainLooper().isCurrentThread()
                ? null : view.getRootSurfaceControl();
        if (window == null || !window.applyTransactionOnDraw(t)) t.apply();
    }

    /** The launcher's view of the icon that is flying. */
    private static View view(Object icon) {
        if (icon == null) return null;
        try {
            Field field = icon.getClass().getDeclaredField("view");
            field.setAccessible(true);
            return (View) field.get(icon);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Finds the launcher's pages, whose scroll position says where the icons are. */
    private static final class Pages {
        private static WeakReference<ViewGroup> found = new WeakReference<>(null);
        private static WeakReference<View> searched = new WeakReference<>(null);

        static ViewGroup find(View inside) {
            if (inside == null || !Looper.getMainLooper().isCurrentThread()) return null;
            View root = inside.getRootView();
            ViewGroup known = found.get();
            if (known != null && known.isAttachedToWindow()) return known;
            if (searched.get() == root) return null;
            searched = new WeakReference<>(root);
            known = search(root, 0);
            found = new WeakReference<>(known);
            return known;
        }

        private static ViewGroup search(View view, int depth) {
            if (!(view instanceof ViewGroup) || depth > 12) return null;
            for (Class<?> type = view.getClass(); type != ViewGroup.class; type = type.getSuperclass()) {
                if (type.getSimpleName().equals("Workspace")) return (ViewGroup) view;
            }
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                ViewGroup hit = search(group.getChildAt(i), depth + 1);
                if (hit != null) return hit;
            }
            return null;
        }
    }
}
