package pentax.wifi;

/** Schedules each shot after the previous capture is confirmed. */
public final class IntervalPlan {
    public record Config(long delayMs, long gapMs, int shots) {
        public Config {
            if (delayMs < 0
                    || delayMs > 86_400_000
                    || gapMs < 0
                    || gapMs > 86_400_000
                    || shots < 1
                    || shots > 9999
                    || delayMs + (shots - 1L) * gapMs > 86_400_000)
                throw new IllegalArgumentException(
                        "Use a delay of 0–86400 seconds, a gap of 0–86400 seconds, 1–9999 shots,"
                                + " and at most 24 hours of planned waiting.");
        }
    }

    public final Config config;
    private long due;
    private int completed;
    private volatile boolean inFlight, stopping, finished;
    private String result = "";

    public IntervalPlan(Config config, long now) {
        this.config = config;
        due = now + config.delayMs();
    }

    public boolean ready(long now) {
        return !finished && !stopping && !inFlight && now >= due;
    }

    public boolean begin(long now) {
        if (!ready(now)) return false;
        inFlight = true;
        return true;
    }

    /** The camera uses numerator.denominator tokens, for example 25.10 for 2.5 seconds. */
    public static long exposureMillis(String token) {
        if (token == null || !token.matches("[0-9]+[./][1-9][0-9]*")) return 0;
        String[] parts = token.split("[./]");
        return (long)
                Math.min(
                        180_000,
                        Math.ceil(
                                1000
                                        * Double.parseDouble(parts[0])
                                        / Double.parseDouble(parts[1])));
    }

    /**
     * Allow long exposures to finish and give the camera time to accept the next shutter request.
     */
    public static long delayAfterConfirmation(long gapMs, long exposureMs, long captureElapsedMs) {
        if (exposureMs < 1000) return gapMs;
        return Math.max(gapMs, Math.max(0, exposureMs - captureElapsedMs) + 500);
    }

    public void confirmed(long now) {
        confirmed(now, 0, 0);
    }

    public void confirmed(long now, long exposureMs, long captureElapsedMs) {
        if (!inFlight) return;
        inFlight = false;
        completed++;
        if (stopping) finish("Stopped · " + completed + " photos");
        else if (completed == config.shots())
            finish("Sequence complete · " + completed + " photos");
        else due = now + delayAfterConfirmation(config.gapMs(), exposureMs, captureElapsedMs);
    }

    public void fail(String reason) {
        inFlight = false;
        finish("Sequence stopped: " + reason);
    }

    public void stop() {
        stopping = true;
        if (!inFlight) finish("Stopped · " + completed + " photos");
    }

    private void finish(String message) {
        finished = true;
        result = message;
    }

    public long untilNext(long now) {
        return Math.max(0, due - now);
    }

    public boolean finished() {
        return finished;
    }

    public boolean inFlight() {
        return inFlight;
    }

    public boolean stopping() {
        return stopping;
    }

    public int completed() {
        return completed;
    }

    public String status(long now) {
        if (finished) return result;
        if (stopping) return "Stopping after the current photo…";
        if (inFlight) return "Interval · taking photo " + (completed + 1) + " / " + config.shots();
        return "Interval · "
                + completed
                + " / "
                + config.shots()
                + " · next in "
                + Math.max(0, (due - now + 999) / 1000)
                + "s";
    }
}
