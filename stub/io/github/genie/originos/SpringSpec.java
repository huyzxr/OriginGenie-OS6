package io.github.genie.originos;

public final class SpringSpec {
    private final double omega;
    private final double damping;
    private final float velocity;
    private final float[] easing;

    public SpringSpec(double omega, double damping, float velocity, float[] easing) {
        this.omega = omega;
        this.damping = damping;
        this.velocity = velocity;
        this.easing = easing;
    }

    public double getOmega() { return omega; }
    public double getDamping() { return damping; }
    public float getVelocity() { return velocity; }
    public float[] getEasing() { return easing; }

    public SpringSpec paced(float speed) {
        return new SpringSpec(omega * speed, damping, velocity * speed, easing);
    }
}
