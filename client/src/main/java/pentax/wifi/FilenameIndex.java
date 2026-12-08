package pentax.wifi;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** One bounded, independent filename read at a time. No image metadata or writes. */
public final class FilenameIndex<T> implements AutoCloseable {
    public interface Read<T> {
        List<T> filenames(String storage) throws Exception;
    }

    private static final int MAX_FAILURES = 3;
    private static final long RETRY_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(10);

    private final Read<T> read;
    private final Consumer<String> diagnostics;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile List<T> snapshot = List.of();
    private Future<?> pending;
    private long nextReadAt;
    private int failures;
    private boolean closed;
    private boolean loaded;
    private String card;

    public FilenameIndex(Read<T> read) {
        this(read, message -> {});
    }

    public FilenameIndex(Read<T> read, Consumer<String> diagnostics) {
        this.read = read;
        this.diagnostics = diagnostics;
    }

    public synchronized void request(String storage, boolean refresh) {
        if (closed || storage == null || pending != null && !pending.isDone()) return;
        long now = System.nanoTime();
        if (storage.equals(card)
                && !refresh
                && (loaded || now < nextReadAt || failures >= MAX_FAILURES)) return;
        if (refresh) failures = 0;
        if (!storage.equals(card)) {
            snapshot = List.of();
            loaded = false;
        }
        card = storage;
        nextReadAt = now + RETRY_INTERVAL_NANOS;
        pending = worker.submit(() -> readFilenames(storage));
    }

    private void readFilenames(String storage) {
        long start = System.nanoTime();
        diagnostics.accept("JPEG filename read started: " + storage);
        try {
            List<T> result = List.copyOf(read.filenames(storage));
            synchronized (this) {
                if (closed) return;
                snapshot = result;
                loaded = true;
                failures = 0;
            }
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            diagnostics.accept(
                    "JPEG filename read completed in "
                            + elapsedMillis
                            + "ms; files="
                            + result.size());
        } catch (Exception e) {
            synchronized (this) {
                if (closed) return;
                failures++;
            }
            diagnostics.accept(
                    "JPEG filename read failed: "
                            + e.getClass().getSimpleName()
                            + " · "
                            + e.getMessage());
        }
    }

    public synchronized boolean loading() {
        return pending != null
                && (!pending.isDone() || !loaded && failures > 0 && failures < MAX_FAILURES);
    }

    public List<T> snapshot() {
        return snapshot;
    }

    @Override
    public synchronized void close() {
        closed = true;
        snapshot = List.of();
        worker.shutdownNow();
    }
}
