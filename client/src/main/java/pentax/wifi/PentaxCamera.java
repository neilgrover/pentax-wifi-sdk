package pentax.wifi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import okhttp3.*;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Java camera client with no Android or Ricoh SDK dependencies. */
public final class PentaxCamera {
    public static final String DEFAULT_URL = "http://192.168.0.1";
    private final HttpUrl base;
    private final ObjectMapper json = new ObjectMapper();
    private final OkHttpClient client;
    private final OkHttpClient shutter;

    private static OkHttpClient.Builder clientBuilder() {
        return new OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .connectionPool(new ConnectionPool(0, 1, TimeUnit.SECONDS))
                .retryOnConnectionFailure(false)
                .followRedirects(false)
                .connectTimeout(7, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS);
    }

    public PentaxCamera(String url) {
        this(url, null);
    }

    public PentaxCamera(String url, java.net.InetAddress localAddress) {
        var builder = clientBuilder();
        if (localAddress != null) builder.socketFactory(new BoundSockets(localAddress));
        client = builder.build();
        shutter = client.newBuilder().readTimeout(180, TimeUnit.SECONDS).build();
        base = HttpUrl.parse(url);
        if (base == null
                || !base.username().isEmpty()
                || !base.password().isEmpty()
                || !base.encodedPath().equals("/")
                || base.query() != null
                || base.fragment() != null) {
            throw new IllegalArgumentException("Use a camera base URL such as " + DEFAULT_URL);
        }
    }

    public record Photo(String storage, String folder, String filename) {
        public Photo {
            if (storage != null && !storage.equals("sd1") && !storage.equals("sd2")) {
                throw new IllegalArgumentException("Storage must be sd1 or sd2");
            }
            validateSegment(folder);
            validateSegment(filename);
        }

        private static void validateSegment(String value) {
            if (value == null
                    || value.isBlank()
                    || value.equals(".")
                    || value.equals("..")
                    || value.contains("/")
                    || value.contains("\\")
                    || value.chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("Invalid camera folder or file name");
            }
        }
    }

    public static final class CaptureRejected extends IOException {
        CaptureRejected(String message) {
            super(message);
        }
    }

    public static final class CaptureUnknown extends IOException {
        CaptureUnknown(Throwable cause) {
            super(
                    "Capture outcome unknown. Check the camera before shooting again. "
                            + cause.getMessage(),
                    cause);
        }
    }

    public JsonNode info() throws IOException {
        return read(endpoint("v1", "props").build());
    }

    /** Camera setting keys accepted by the Wi-Fi API. */
    public enum Setting {
        SHUTTER("tv"),
        APERTURE("av"),
        ISO("sv"),
        EXPOSURE_COMPENSATION("xv"),
        WHITE_BALANCE("WBMode"),
        CUSTOM_IMAGE("effect"),
        DIGITAL_FILTER("filter"),
        JPEG_QUALITY("stillSize");

        private final String key;

        Setting(String key) {
            this.key = key;
        }
    }

    public record SettingValue(String current, List<String> choices) {}

    /** Read values from an existing props response to avoid another camera request. */
    public static SettingValue setting(JsonNode properties, Setting setting) {
        JsonNode current = properties.path(setting.key);
        var choices = new ArrayList<String>();
        JsonNode available = properties.path(setting.key + "List");
        if (available.isArray()) {
            for (JsonNode value : available) {
                if (value.isTextual() || value.isNumber()) choices.add(value.asText());
            }
        }
        return new SettingValue(
                current.isTextual() || current.isNumber() ? current.asText() : null,
                List.copyOf(choices));
    }

    public SettingValue readSetting(Setting setting) throws IOException {
        return setting(info(), setting);
    }

    /** Send one setting write. Use readSetting to check the value the camera applied. */
    public void set(Setting setting, String value) throws IOException {
        if (value == null || value.isBlank())
            throw new IllegalArgumentException("Setting value is required");
        FormBody form = new FormBody.Builder().add(setting.key, value).build();
        String encodedValue = form.encodedValue(0);
        // Ricoh's text/plain settings endpoint expects a literal plus in signed EV tokens.
        if (setting == Setting.EXPOSURE_COMPENSATION && value.matches("[+][0-9]+([.][0-9]+)?")) {
            encodedValue = value;
        }
        control(
                "Camera setting",
                "PUT",
                form.encodedName(0) + "=" + encodedValue,
                "v1",
                "params",
                "camera");
    }

    public boolean focus() throws IOException {
        return focused(control("Autofocus", "POST", "", "v1", "lens", "focus"));
    }

    /** Coordinates are percentages of the live view frame from its top left. */
    public void focusAt(int x, int y) throws IOException {
        if (x < 0 || x > 100 || y < 0 || y > 100) {
            throw new IllegalArgumentException(
                    "Focus coordinates must be percentages from 0 to 100");
        }
        if (!focused(control("Autofocus", "POST", "pos=" + x + "," + y, "v1", "lens", "focus"))) {
            throw new IOException("Camera could not achieve focus at that position.");
        }
    }

    public void resetExposure() throws IOException {
        control("Exposure reset", "PUT", "", "v1", "params", "camera");
    }

    private static boolean focused(JsonNode response) throws IOException {
        if (!response.path("focused").isBoolean()) {
            throw new IOException("Camera did not report whether focus was achieved.");
        }
        return response.path("focused").booleanValue();
    }

    private JsonNode control(String operation, String method, String body, String... path)
            throws IOException {
        Request request =
                new Request.Builder()
                        .url(endpoint(path).build())
                        .method(method, RequestBody.create(MediaType.parse("text/plain"), body))
                        .build();
        try (Response response = client.newCall(request).execute()) {
            if (response.code() == 412) throw precondition(operation);
            JsonNode result = responseJson(response);
            if (result.path("errCode").asInt() == 412) throw precondition(operation);
            requireSuccess(result);
            return result;
        }
    }

    private static IOException precondition(String operation) {
        return new IOException(
                operation.equals("Autofocus")
                        ? "Autofocus unavailable. Check the camera focus switch is set to AF (412)."
                        : operation + " unavailable in the current camera state (412).");
    }

    /** Create a live view stream. The first nextFrame call opens the HTTP connection. */
    public LiveView liveView() {
        return new LiveView(
                client.newCall(
                        new Request.Builder().url(endpoint("v1", "liveview").build()).build()));
    }

    /** Read on a worker thread. Another thread may call close to cancel a pending read. */
    public static final class LiveView implements AutoCloseable {
        private final Call call;
        private volatile Response response;
        private InputStream input;

        private LiveView(Call call) {
            this.call = call;
        }

        /** Return one complete JPEG, or null when the stream ends. */
        /** Deliver frames on the caller's worker thread until EOF, close, or an I/O error. */
        public void readFrames(Events events) throws IOException {
            IOException failure = null;
            try {
                for (byte[] jpeg; (jpeg = nextFrame()) != null; ) {
                    events.liveViewFrame(jpeg);
                }
            } catch (IOException e) {
                failure = e;
                throw e;
            } finally {
                try {
                    events.liveViewEnded(failure);
                } catch (RuntimeException ignored) {
                    // Preserve the stream's outcome if notification fails.
                }
            }
        }

        public byte[] nextFrame() throws IOException {
            if (call.isCanceled()) return null;
            try {
                if (input == null) {
                    Response opened = call.execute();
                    response = opened;
                    if (call.isCanceled()) {
                        opened.close();
                        return null;
                    }
                    if (!opened.isSuccessful() || opened.body() == null) {
                        throw new IOException("Live view failed (HTTP " + opened.code() + ")");
                    }
                    input = new BufferedInputStream(opened.body().byteStream());
                }
                byte[] frame = LiveFrames.next(input);
                if (frame == null) close();
                return frame;
            } catch (IOException e) {
                boolean canceled = call.isCanceled();
                close();
                if (canceled) return null;
                throw e;
            }
        }

        @Override
        public void close() {
            call.cancel();
            Response opened = response;
            if (opened != null) opened.close();
        }
    }

    public record CardStatus(
            String slot, boolean available, boolean writable, int shotsRemaining) {}

    public List<CardStatus> cards() throws IOException {
        return cards(info());
    }

    /** Parse a previously fetched properties response without a camera request. */
    public static List<CardStatus> cards(JsonNode properties) {
        List<CardStatus> cards = new ArrayList<>();
        for (JsonNode card : properties.path("storages")) {
            cards.add(
                    new CardStatus(
                            card.path("name").asText(),
                            card.path("available").asBoolean(),
                            card.path("writable").asBoolean(),
                            card.path("remain").asInt(-1)));
        }
        return List.copyOf(cards);
    }

    public List<Photo> list(String storage) throws IOException {
        return listedPhotos(read(photoListUrl(base, storage)), storage);
    }

    public static HttpUrl photoListUrl(HttpUrl base, String storage) {
        if (!"sd1".equals(storage) && !"sd2".equals(storage)) {
            throw new IllegalArgumentException("Storage must be sd1 or sd2");
        }
        return base.newBuilder()
                .addPathSegment("v1")
                .addPathSegment("photos")
                .addQueryParameter("storage", storage)
                .build();
    }

    /** Parse one slot's listing in camera order. The slot is part of each photo's identity. */
    public static List<Photo> listedPhotos(JsonNode response, String storage) throws IOException {
        JsonNode dirs = response.path("dirs");
        if (!dirs.isArray()) throw new IOException("Camera filename list missing directories");
        List<Photo> photos = new ArrayList<>();
        for (JsonNode dir : dirs) {
            String folder = dir.path("name").asText();
            if (folder.isBlank()) throw new IOException("Camera filename list missing folder name");
            JsonNode files = dir.path("files");
            if (files.isMissingNode() || files.isNull()) continue;
            if (!files.isArray()) throw new IOException("Invalid camera filename list");
            for (JsonNode file : files) {
                if (!file.isTextual() || file.asText().isBlank())
                    throw new IOException("Invalid camera filename");
                try {
                    photos.add(new Photo(storage, folder, file.textValue()));
                } catch (IllegalArgumentException e) {
                    throw new IOException("Invalid camera photo identity", e);
                }
            }
        }
        return List.copyOf(photos);
    }

    /** Read the camera's metadata for one photo. Available fields depend on firmware. */
    public JsonNode photoMetadata(Photo photo) throws IOException {
        HttpUrl.Builder url = endpoint("v1", "photos", photo.folder(), photo.filename(), "info");
        if (photo.storage() != null) url.addQueryParameter("storage", photo.storage());
        return read(url.build());
    }

    public enum CaptureState {
        CONFIRMED,
        NO_REPORTED_PHOTO,
        REJECTED,
        UNKNOWN,
        FAILED
    }

    /** The latest camera report is historical until compared with a pre-shot baseline. */
    public record CaptureStatus(CaptureState state, Photo photo) {}

    public CaptureStatus captureStatus() throws IOException {
        Photo photo = capturePhoto(read(endpoint("v1", "photos", "latest", "info").build()));
        return new CaptureStatus(
                photo == null ? CaptureState.NO_REPORTED_PHOTO : CaptureState.CONFIRMED, photo);
    }

    public Photo latest() throws IOException {
        return captureStatus().photo();
    }

    public interface Events {
        default void captureFinished(CaptureStatus status, IOException failure) {}

        default void liveViewFrame(byte[] jpeg) {}

        default void liveViewEnded(IOException failure) {}
    }

    /** Observe the outcome on the caller thread. This overload performs no extra reads. */
    public Photo capture(boolean autofocus, Events events)
            throws IOException, InterruptedException {
        java.util.Objects.requireNonNull(events);
        Photo photo;
        try {
            photo = capture(autofocus);
        } catch (IOException failure) {
            CaptureState state =
                    failure instanceof CaptureRejected
                            ? CaptureState.REJECTED
                            : failure instanceof CaptureUnknown
                                    ? CaptureState.UNKNOWN
                                    : CaptureState.FAILED;
            notifyCapture(events, new CaptureStatus(state, null), failure);
            throw failure;
        }
        notifyCapture(events, new CaptureStatus(CaptureState.CONFIRMED, photo), null);
        return photo;
    }

    private static void notifyCapture(Events events, CaptureStatus status, IOException failure) {
        try {
            events.captureFinished(status, failure);
        } catch (RuntimeException ignored) {
            // A listener failure must not turn a confirmed shot into a retryable failure.
        }
    }

    /** Run a sequence on the caller's worker thread. Each gap starts after confirmation. */
    public void captureSequence(IntervalPlan.Config config, boolean autofocus, Events events)
            throws IOException, InterruptedException {
        java.util.Objects.requireNonNull(events);
        Thread.sleep(config.delayMs());
        long exposureMs =
                config.shots() > 1
                        ? IntervalPlan.exposureMillis(readSetting(Setting.SHUTTER).current())
                        : 0;
        for (int shot = 0; shot < config.shots(); shot++) {
            long started = System.nanoTime();
            capture(autofocus, events);
            if (shot + 1 < config.shots()) {
                long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                Thread.sleep(
                        IntervalPlan.delayAfterConfirmation(config.gapMs(), exposureMs, elapsed));
            }
        }
    }

    public Photo capture(boolean autofocus) throws IOException, InterruptedException {
        Photo before = latest();
        Request request =
                new Request.Builder()
                        .url(endpoint("v1", "camera", "shoot").build())
                        .post(
                                RequestBody.create(
                                        MediaType.parse("application/x-www-form-urlencoded"),
                                        autofocus ? "af=on" : ""))
                        .build();
        try {
            Photo receipt;
            try (Response response = shutter.newCall(request).execute()) {
                if (isRejection(response.code()))
                    throw new CaptureRejected(
                            "Camera rejected capture (HTTP " + response.code() + ")");
                JsonNode result = responseJson(response);
                int code = result.path("errCode").asInt(-1);
                if (isRejection(code))
                    throw new CaptureRejected(
                            "Camera rejected capture ("
                                    + code
                                    + "): "
                                    + result.path("errMsg").asText());
                requireSuccess(result);
                receipt = capturePhoto(result);
            }
            long start = System.nanoTime();
            while (receipt == null || receipt.equals(before)) {
                if (System.nanoTime() - start >= TimeUnit.SECONDS.toNanos(90)) {
                    throw new IOException("The camera did not report a new photo in time");
                }
                Thread.sleep(400);
                receipt = latest();
            }
            return receipt;
        } catch (CaptureRejected e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CaptureUnknown(e);
        } catch (IOException | IllegalArgumentException e) {
            throw new CaptureUnknown(e);
        }
    }

    public void download(Photo photo, OutputStream destination) throws IOException {
        transfer(photo, null, destination);
    }

    /** Stream the camera thumbnail, including for RAW files when available. */
    public void thumbnail(Photo photo, OutputStream destination) throws IOException {
        transfer(photo, "thumb", destination);
    }

    /** Stream the camera's reduced-size preview when available. */
    public void preview(Photo photo, OutputStream destination) throws IOException {
        transfer(photo, "view", destination);
    }

    /** Build a photo request for callers that manage their own transport and scheduling. */
    public static Request photoRequest(HttpUrl base, Photo photo, String size) {
        HttpUrl.Builder url =
                base.newBuilder()
                        .addPathSegment("v1")
                        .addPathSegment("photos")
                        .addPathSegment(photo.folder())
                        .addPathSegment(photo.filename());
        if (size != null) url.addQueryParameter("size", size);
        if (photo.storage() != null) url.addQueryParameter("storage", photo.storage());
        return new Request.Builder().url(url.build()).get().build();
    }

    private void transfer(Photo photo, String size, OutputStream destination) throws IOException {
        try (Response response = client.newCall(photoRequest(base, photo, size)).execute()) {
            String type = response.header("Content-Type", "").toLowerCase(java.util.Locale.ROOT);
            if (!response.isSuccessful()
                    || response.body() == null
                    || type.contains("json")
                    || type.startsWith("text/")) {
                throw new IOException("Camera image unavailable (HTTP " + response.code() + ")");
            }
            try (InputStream in = response.body().byteStream()) {
                long count = 0;
                byte[] buffer = new byte[32 * 1024];
                for (int length; (length = in.read(buffer)) != -1; ) {
                    destination.write(buffer, 0, length);
                    count += length;
                }
                long expected = response.body().contentLength();
                if (count == 0 || (expected >= 0 && count != expected)) {
                    throw new IOException("Camera download was empty or incomplete");
                }
            }
        }
    }

    private HttpUrl.Builder endpoint(String... segments) {
        HttpUrl.Builder url = base.newBuilder();
        for (String segment : segments) url.addPathSegment(segment);
        return url;
    }

    private JsonNode read(HttpUrl url) throws IOException {
        try (Response response = client.newCall(new Request.Builder().url(url).build()).execute()) {
            JsonNode result = responseJson(response);
            requireSuccess(result);
            return result;
        }
    }

    private JsonNode responseJson(Response response) throws IOException {
        if (!response.isSuccessful() || response.body() == null) {
            throw new IOException("Camera request failed (HTTP " + response.code() + ")");
        }
        JsonNode result = json.readTree(response.body().byteStream());
        if (result == null || !result.path("errCode").isInt()) {
            throw new IOException("Camera response missing status");
        }
        return result;
    }

    private static void requireSuccess(JsonNode result) throws IOException {
        if (result.path("errCode").intValue() != 200) {
            throw new IOException(
                    "Camera error "
                            + result.path("errCode")
                            + ": "
                            + result.path("errMsg").asText());
        }
    }

    private static Photo capturePhoto(JsonNode result) throws IOException {
        JsonNode captured = result.path("captured");
        if (!captured.isBoolean()) throw new IOException("Camera response missing capture state");
        if (!captured.booleanValue()) return null;
        String folder = result.path("dir").textValue();
        String filename = result.path("file").textValue();
        if (folder == null || folder.isBlank() || filename == null || filename.isBlank())
            return null;
        return new Photo(null, folder, filename);
    }

    private static boolean isRejection(int status) {
        return status >= 400 && status < 500 && status != 408;
    }
}
