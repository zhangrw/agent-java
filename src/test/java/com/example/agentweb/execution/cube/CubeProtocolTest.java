package com.example.agentweb.execution.cube;

import java.io.*;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class CubeProtocolTest {
    static byte[] frame(int flags, String json) throws Exception {
        var bytes = new ByteArrayOutputStream(); var data = new DataOutputStream(bytes);
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);
        data.writeByte(flags); data.writeInt(payload.length); data.write(payload); return bytes.toByteArray();
    }
    static InputStream stream(byte[]... frames) throws Exception {
        var bytes = new ByteArrayOutputStream(); for (var frame : frames) bytes.write(frame);
        return new ByteArrayInputStream(bytes.toByteArray());
    }
    @Test void decodesOutputNonzeroExitAndTruncation() throws Exception {
        var input = stream(frame(0, "{\"event\":{\"data\":{\"stdout\":\"aGVsbG8=\",\"stderr\":\"ZXJyb3I=\"}}}"),
                frame(0, "{\"event\":{\"end\":{\"exitCode\":7}}}"), frame(2, "{}"));
        var result = CubeSandboxProvider.decode(input, 7);
        assertThat(result.exitCode()).isEqualTo(7); assertThat(result.stdout()).isEqualTo("hello");
        assertThat(result.stderr()).isEqualTo("er"); assertThat(result.truncated()).isTrue();
    }
    @Test void acceptsLegacyStatusAndStopsAtTrailer() throws Exception {
        var result = CubeSandboxProvider.decode(stream(frame(0, "{\"event\":{\"end\":{\"status\":\"exit status 23\"}}}"), frame(2, "{}"), frame(0, "invalid")), 1024);
        assertThat(result.exitCode()).isEqualTo(23);
    }
    @Test void rejectsTruncatedCompressedMissingEndAndTrailerErrors() throws Exception {
        assertThatThrownBy(() -> CubeSandboxProvider.decode(new ByteArrayInputStream(new byte[]{0, 0}), 1024)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> CubeSandboxProvider.decode(stream(frame(1, "{}")), 1024)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> CubeSandboxProvider.decode(stream(frame(2, "{}")), 1024)).isInstanceOf(IOException.class).hasMessageContaining("EndEvent");
        assertThatThrownBy(() -> CubeSandboxProvider.decode(stream(frame(2, "{\"error\":{\"code\":\"deadline_exceeded\"}}")), 1024)).isInstanceOf(IOException.class);
    }
}
