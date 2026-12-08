package pentax.wifi;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** Bounded progressive work; briefly defers to SDK listing, then prioritizes visible previews. */
public final class ThumbnailLoader {
    public interface Fetch {
        byte[] read() throws IOException;
    }

    private static final int FETCHES_PER_PAGE = 2;
    private static final int MAX_ATTEMPTS = 3;
    private static final long LISTING_HEAD_START_MS = 3_000;
    private static final long RETRY_DELAY_MS = 10_000;

    private final BooleanSupplier listing;
    private final LongSupplier clock;
    private final Map<String, byte[]> cache =
            new LinkedHashMap<>(96, .75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, byte[]> entry) {
                    return size() > 96;
                }
            };

    private record Attempt(int count, long retryAt) {}

    private final Map<String, Attempt> attempts =
            new LinkedHashMap<>(128, .75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Attempt> entry) {
                    return size() > 192;
                }
            };
    private int budget;
    private long blockedSince = -1;
    private boolean visiblePreviewPriority;

    public ThumbnailLoader(BooleanSupplier listing) {
        this(listing, System::currentTimeMillis);
    }

    public ThumbnailLoader(BooleanSupplier listing, LongSupplier clock) {
        this.listing = listing;
        this.clock = clock;
    }

    public void beginPage(boolean refresh) {
        budget = FETCHES_PER_PAGE;
        visiblePreviewPriority = false;
        if (refresh) {
            attempts.clear();
            blockedSince = -1;
        }
    }

    public byte[] thumbnail(String id, Fetch fetch) {
        byte[] found = cache.get(id);
        if (found != null) return found;
        Attempt previous = attempts.get(id);
        if (budget == 0
                || (previous != null
                        && (previous.count() >= MAX_ATTEMPTS
                                || clock.getAsLong() < previous.retryAt()))) return null;
        if (listing.getAsBoolean() && !visiblePreviewPriority) {
            if (blockedSince < 0) blockedSince = clock.getAsLong();
            if (clock.getAsLong() - blockedSince < LISTING_HEAD_START_MS) return null;
            visiblePreviewPriority = true;
            blockedSince = clock.getAsLong();
        } else if (!visiblePreviewPriority) blockedSince = -1;
        budget--;
        int count = previous == null ? 1 : previous.count() + 1;
        try {
            byte[] data = fetch.read();
            if (data == null || data.length < 4 || (data[0] & 255) != 255 || (data[1] & 255) != 216)
                throw new IOException("Invalid thumbnail");
            seed(id, data);
            return data;
        } catch (IOException e) {
            attempts.put(id, new Attempt(count, clock.getAsLong() + RETRY_DELAY_MS));
            return null;
        }
    }

    public void invalidate(String id) {
        cache.remove(id);
        attempts.remove(id);
    }

    public byte[] cached(String id) {
        return cache.get(id);
    }

    public void seed(String id, byte[] bytes) {
        if (bytes != null) {
            cache.put(id, bytes);
            attempts.remove(id);
        }
    }

    public void adopt(String from, String to) {
        byte[] bytes = cache.get(from);
        if (bytes != null && !cache.containsKey(to)) cache.put(to, bytes);
    }

    public boolean pending(String id) {
        Attempt attempt = attempts.get(id);
        return !cache.containsKey(id) && (attempt == null || attempt.count() < MAX_ATTEMPTS);
    }

    public void clear() {
        cache.clear();
        attempts.clear();
        budget = 0;
        blockedSince = -1;
        visiblePreviewPriority = false;
    }
}
