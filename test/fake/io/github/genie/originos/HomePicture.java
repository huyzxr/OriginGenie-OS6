package io.github.genie.originos;

import kotlin.jvm.functions.Function0;

/** Stands in for the real class in VerifyEngineSwitchTest; the field has the same name. */
public final class HomePicture {
    private final Function0<Boolean> idle;

    public HomePicture(Function0<Boolean> idle) {
        this.idle = idle;
    }

    int landings;

    public void landed() {
        landings++;
    }

    boolean free() {
        return idle.invoke();
    }
}
