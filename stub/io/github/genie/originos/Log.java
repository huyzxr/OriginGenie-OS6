package io.github.genie.originos;

public final class Log {
    public static final Log INSTANCE = new Log();
    private Log() {}
    public void i(String message) {}
    public void e(String message, Throwable error) {}
}
