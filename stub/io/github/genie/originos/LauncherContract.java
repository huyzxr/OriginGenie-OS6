package io.github.genie.originos;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import kotlin.Pair;
import kotlin.Triple;

public final class LauncherContract {
    ClassLoader loader;
    Class<?> bridge;
    List<Method> starts;
    Method cancel;
    Method progress;
    Method interrupt;
    List<Method> leashUpdates;
    List<Method> reversals;
    Method retarget;
    Method shift;
    Method opacity;
    Method callback;
    Class<?> transition;
    Field scene;
    Field open;
    Field binder;
    Field targets;
    Field placeholders;
    Springs springs;
    Springs vSprings;
    Field valueStart;
    Field valueEnd;
    Field valueDamping;
    Field valueStiffness;
    Field valueVelocity;
    Field valueModel;
    Field valueDuration;
    Field valueBounce;
    Field valueLateDuration;
    Field valueEasing;
    List<Triple<Class<?>, Field, Springs>> reversalRects;
    List<Field> reversalIconStart;
    Method launcherWindow;
    Class<?> remoteTarget;
    Class<?> target;
    Class<?> wrapper;
    Field targetLeash;
    Field targetActivity;
    Field targetApp;
    Field targetBounds;
    Field wrapped;
    Constructor<?> wrap;
    Class<?> placeholder;
    Field placeholderLeash;
    Field placeholderBounds;
    Pair<Method, Method> placements;
    IconAccess icons;
    List<Pair<Field, Field>> iconFlags;
    ConcurrentHashMap<Class<?>, List<Field>> pacedFields;

    static final class IconAccess {
        public IconAccess(
                Method controller,
                Method item,
                Method info,
                Field bitmap,
                Field content,
                Method floating,
                Method view) {}
    }

    final class Springs {
        public Springs(String owner, String rects, String value) {}
    }
}
