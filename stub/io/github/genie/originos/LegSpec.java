package io.github.genie.originos;

public final class LegSpec {
    private final SpringSpec x;
    private final SpringSpec y;
    private final SpringSpec width;
    private final SpringSpec crop;

    public LegSpec(SpringSpec x, SpringSpec y, SpringSpec width, SpringSpec crop) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.crop = crop;
    }

    public SpringSpec getX() { return x; }
    public SpringSpec getY() { return y; }
    public SpringSpec getWidth() { return width; }
    public SpringSpec getCrop() { return crop; }

    public LegSpec paced(float speed) {
        return new LegSpec(x.paced(speed), y.paced(speed), width.paced(speed), crop.paced(speed));
    }
}
