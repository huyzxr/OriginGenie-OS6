package io.github.genie.originos;

import android.graphics.RectF;

public final class WindowGeometry {
    private final int width;
    private final int height;
    private final RectF icon;

    public WindowGeometry(int width, int height, RectF icon) {
        this.width = width;
        this.height = height;
        this.icon = icon;
    }

    public int getWidth() { return width; }
    public int getHeight() { return height; }
    public RectF getIcon() { return icon; }
}
