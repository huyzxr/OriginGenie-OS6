package io.github.genie.originos;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.view.SurfaceControl;

public final class LayerCapture {
    public static final class SecureContent extends Exception {
        private static final long serialVersionUID = 1L;
    }

    public Bitmap take(SurfaceControl layer, Rect bounds, float scale, boolean checked) throws SecureContent {
        return null;
    }
}
