package dev.fraud.decision;

/** Earlier activity of both accounts. Never includes the payment being decided. */
public record History(Window orig, Window dest, boolean available) {
    public record Window(long count1h, long cents1h, long count24h, long cents24h) {
        static final Window EMPTY = new Window(0, 0, 0, 0);
    }

    static final History UNAVAILABLE = new History(Window.EMPTY, Window.EMPTY, false);
}
