package io.github.genie.originos;

/** Only whether it works on this phone, and whether it was asked to get ready. */
final class FlowSession {
    static boolean works = true;
    static int warmed;

    private FlowSession() {}

    static boolean works() { return works; }
    static void warm() { warmed++; }
}
