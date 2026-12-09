package bluemaphighlight.live;

/** Server-thread cost of live updates since startup, for {@code /bmhighlight status}. Server thread only. */
public final class LiveStats {

    long events;
    long marked;
    long snapshots;
    long snapshotNanos;

    public void snapshot(long nanos) {
        snapshots++;
        snapshotNanos += nanos;
    }

    public String summary() {
        return String.format("Live: %d block events, %d marked a chunk; %d snapshots, %.1f ms on the server thread",
                events, marked, snapshots, snapshotNanos / 1e6);
    }
}
