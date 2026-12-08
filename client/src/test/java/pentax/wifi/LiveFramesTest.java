package pentax.wifi;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.HexFormat;
import static org.junit.Assert.*;

public class LiveFramesTest {
    @Test public void readsFramesAcrossMultipartHeadersAndIgnoresEmbeddedJpegMarkers() throws IOException {
        byte[] frame = HexFormat.of().parseHex("ffd8ffe10006ffd8ffd9ffda0002ff00ffd9");
        var wire = new java.io.ByteArrayOutputStream();
        wire.writeBytes("--boundary\r\nContent-Type: image/jpeg\r\n\r\n".getBytes());
        wire.writeBytes(frame);
        wire.writeBytes("\r\n--boundary\r\n\r\n".getBytes());
        wire.writeBytes(frame);
        var input = new ByteArrayInputStream(wire.toByteArray());
        assertArrayEquals(frame, LiveFrames.next(input));
        assertArrayEquals(frame, LiveFrames.next(input));
        assertNull(LiveFrames.next(input));
    }

    @Test public void rejectsTruncatedFrames() {
        var input = new ByteArrayInputStream(HexFormat.of().parseHex("ffd8ffe1000600"));
        assertThrows(IOException.class, () -> LiveFrames.next(input));
    }
}
