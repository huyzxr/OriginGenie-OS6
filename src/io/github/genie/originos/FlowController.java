package io.github.genie.originos;

import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.IBinder;
import android.view.SurfaceControl;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import kotlin.Unit;
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function1;

/**
 * The launcher's side of the "Optimized" mode: decides which animations are replaced (by the rules of 1.8) and
 * passes what the launcher reports on to the right {@link FlowSession}.
 */
final class FlowController {

    private static final Function0<Unit> NOTHING = () -> Unit.INSTANCE;

    private final LauncherContract contract;
    private final Function0<Config> settings;
    private final Function1<Integer, Float> progress;
    private final Runnable landed;
    private final ArrayList<FlowSession> sessions = new ArrayList<>();
    /** A closing the finger took hold of again; it waits for what comes next. */
    private volatile FlowSession waiting;

    /** What has to be undone after the launcher has started its animation. */
    static final class Pending {
        private final FlowSession session;
        private final LauncherContract.Window window;
        private final Object original;
        private final List<Function0<Unit>> undo;

        private Pending(FlowSession session, LauncherContract.Window window, Object original,
                List<Function0<Unit>> undo) {
            this.session = session;
            this.window = window;
            this.original = original;
            this.undo = undo;
        }
    }

    FlowController(LauncherContract contract, Function0<Config> settings, Runnable landed) {
        this.contract = contract;
        this.settings = settings;
        this.landed = landed;
        progress = handle -> {
            try {
                return (Float) contract.getProgress().invoke(null, handle);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        };
    }

    boolean idle() {
        if (waiting != null) return false;
        synchronized (sessions) {
            return sessions.isEmpty();
        }
    }

    // ---- start -------------------------------------------------------------------------------------------

    Pending beforeStart(Object transition) {
        if (transition == null) return null;
        List<FlowSession> running;
        synchronized (sessions) {
            running = new ArrayList<>(sessions);
        }
        for (FlowSession session : running) session.leave(true);
        FlowSession kept;
        synchronized (this) {
            kept = waiting;
            waiting = null;
        }
        Pending pending = null;
        try {
            pending = begin(transition, kept);
        } finally {
            if (pending == null && kept != null) kept.end(null);
        }
        return pending;
    }

    private Pending begin(Object transition, FlowSession kept) {
        Config config = settings.invoke();
        if (config == null) return null;
        boolean opening = contract.isOpening(transition);
        Style style = config.style(opening);
        LauncherContract.Launch launch = contract.launch(transition, style.getSpeed());
        if (launch == null || !contract.isIconScene(transition) || !style.getOn()) return null;
        LauncherContract.Window window = contract.window(transition);
        if (window == null) return null;
        Rect bounds = window.getBounds();
        if (bounds.left != 0 || bounds.top != 0 || bounds.isEmpty() || bounds.width() >= bounds.height()) return null;

        FlowSession origin = opening && kept != null && kept.continuesFrom(window.getLeash(), launch.getFrom())
                ? kept : null;
        RectF target = origin != null ? origin.icon() : opening ? launch.getFrom() : launch.getTo();
        if (target.isEmpty() || launch.getFrom().isEmpty() || target.width() > bounds.width() * 0.5f) return null;
        SurfaceControl root = contract.launcherSurface();
        if (root == null) return null;

        for (FlowSession old : take(session -> session.owns(window.getLeash()))) old.end(null);
        FlyingIcon icon = contract.flyingIcon();
        float fullRadius = opening ? launch.getToRadius() : launch.getFromRadius();
        float iconRadius = origin != null ? origin.getIconRadius()
                : opening ? launch.getFromRadius() : launch.getToRadius();
        FlowSession session = new FlowSession(root, window.getLeash(),
                new WindowGeometry(bounds.width(), bounds.height(), new RectF(target)), new RectF(launch.getFrom()),
                launch.getFromAlpha(), fullRadius, iconRadius, opening, launch.getLeg(), config, progress,
                contract.callbackOf(transition), icon);
        Object original = window.getList().get(window.getIndex());
        Object redirected = contract.redirect(window, session.getProxy());
        if (kept != null) {
            if (kept.precedes(window.getLeash(), target)) session.takeOver(kept);
            else kept.end(null);
        }
        session.attach();
        window.getList().set(window.getIndex(), redirected);

        List<Function0<Unit>> undo = new ArrayList<>();
        undo.add(contract.delayIcon(transition));
        undo.add(icon != null ? contract.holdIcon(transition) : NOTHING);
        undo.add(contract.pace(transition, style.getSpeed()));
        return new Pending(session, window, original, undo);
    }

    void afterStart(Pending pending, int handle) {
        pending.window.getList().set(pending.window.getIndex(), pending.original);
        for (Function0<Unit> undo : pending.undo) undo.invoke();
        if (handle < 0) {
            Log.INSTANCE.i("SurfaceFlinger refused the animation: " + handle);
            pending.session.end(null);
            return;
        }
        synchronized (sessions) {
            sessions.add(pending.session);
        }
        pending.session.begin(handle);
    }

    // ---- while it runs -----------------------------------------------------------------------------------

    Function0<Unit> beforeReversal(int handle, boolean opening, Object data) {
        FlowSession session = find(handle);
        if (session == null) return NOTHING;
        contract.delayReversalIcon(data);
        return contract.pace(data, session.speed(opening));
    }

    void reversed(int handle, boolean opening, Object data) {
        FlowSession session = find(handle);
        if (session != null) session.reverse(opening, contract.reversalLeg(data));
    }

    void retargeted(int handle, RectF icon) {
        FlowSession session = icon.isEmpty() ? null : find(handle);
        if (session != null) session.retarget(icon);
    }

    void shifted(int handle, float x, float y) {
        FlowSession session = find(handle);
        if (session != null) session.shift(x, y);
    }

    void faded(int handle, float opacity) {
        FlowSession session = opacity >= 0.5f ? null : find(handle);
        if (session != null) session.leave(false);
    }

    ArrayList<Object> leashesReplaced(int handle, List<?> leashes) {
        FlowSession session = find(handle);
        if (session == null) return null;
        Object only = leashes.size() == 1 ? leashes.get(0) : null;
        if (!(only instanceof SurfaceControl) || !((SurfaceControl) only).isValid()) {
            ended(handle);
            return null;
        }
        session.adopt((SurfaceControl) only);
        ArrayList<Object> replaced = new ArrayList<>();
        replaced.add(session.getProxy());
        return replaced;
    }

    void interrupted(int handle, List<Float> state) {
        for (FlowSession session : take(s -> s.getHandle() == handle)) {
            if (!session.hold(state)) {
                session.end(state);
                continue;
            }
            FlowSession before;
            synchronized (this) {
                before = waiting;
                waiting = session;
            }
            if (before != null) before.end(null);
        }
    }

    boolean getWaits() {
        return waiting != null;
    }

    void placed(SurfaceControl surface, Matrix matrix) {
        FlowSession session = waiting;
        if (session != null && session.owns(surface)) session.placed(matrix);
    }

    void cropped(SurfaceControl surface, Rect area) {
        FlowSession session = waiting;
        if (session != null && area != null && !area.isEmpty() && session.owns(surface)) session.cropped(area.height());
    }

    // ---- end ---------------------------------------------------------------------------------------------

    void ended(int handle) {
        for (FlowSession session : take(s -> s.getHandle() == handle)) finish(session);
    }

    void ended(IBinder callback) {
        for (FlowSession session : take(s -> s.getCallback() == callback)) finish(session);
    }

    private void finish(FlowSession session) {
        boolean closing = !session.isOpening();
        session.end(null);
        if (closing) landed.run();
    }

    private FlowSession find(int handle) {
        synchronized (sessions) {
            for (int i = sessions.size() - 1; i >= 0; i--) {
                if (sessions.get(i).getHandle() == handle) return sessions.get(i);
            }
        }
        return null;
    }

    private List<FlowSession> take(Predicate<FlowSession> match) {
        List<FlowSession> taken = new ArrayList<>();
        synchronized (sessions) {
            for (FlowSession session : sessions) if (match.test(session)) taken.add(session);
            sessions.removeAll(taken);
        }
        return taken;
    }
}
