package pentax.wifi;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** Read bounded JPEG frames from the camera's HTTP live preview stream. */
final class LiveFrames {
    private static final int FRAME_LIMIT = 4 * 1024 * 1024;
    private static final int HEADER_LIMIT = 64 * 1024;

    static byte[] next(InputStream input) throws IOException {
        int previous = -1;
        for (int i = 0; i < HEADER_LIMIT; i++) {
            int value = input.read();
            if (value < 0) return null;
            if (previous == 0xff && value == 0xd8) {
                ByteArrayOutputStream frame = new ByteArrayOutputStream(128 * 1024);
                frame.write(previous);
                frame.write(value);
                return readJpeg(input, frame);
            }
            previous = value;
        }
        throw new IOException("Live view response did not contain a JPEG frame");
    }

    private static byte[] readJpeg(InputStream input, ByteArrayOutputStream frame)
            throws IOException {
        int previous = 0;
        boolean scan = false;
        while (frame.size() < FRAME_LIMIT) {
            int value = read(input, frame);
            if (previous == 0xff) {
                if (value == 0xd9) return frame.toByteArray();
                if (value != 0xff
                        && value != 0
                        && !(value >= 0xd0 && value <= 0xd7)
                        && value != 1) {
                    if (!scan || value >= 0xc0) {
                        int size = read(input, frame) * 256 + read(input, frame);
                        if (size < 2 || frame.size() + size - 2 > FRAME_LIMIT)
                            throw new IOException("Invalid live view JPEG segment");
                        for (int j = 2; j < size; j++) read(input, frame);
                        scan = value == 0xda;
                        previous = 0;
                        continue;
                    }
                }
            }
            previous = value;
        }
        throw new IOException("Live view JPEG exceeds frame limit");
    }

    private static int read(InputStream input, ByteArrayOutputStream frame) throws IOException {
        int value = input.read();
        if (value < 0) throw new IOException("Live view ended in the middle of a frame");
        frame.write(value);
        return value;
    }
}
