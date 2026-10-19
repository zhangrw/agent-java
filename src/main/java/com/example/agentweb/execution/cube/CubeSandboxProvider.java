package com.example.agentweb.execution.cube;

import com.example.agentweb.execution.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.*;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

/** CubeSandbox v0.9.1 control REST + envd Connect/JSON and native file transfer. */
@Component
public final class CubeSandboxProvider implements SandboxProvider {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final MediaType JSON_TYPE = MediaType.get("application/json");
    private static final MediaType CONNECT_TYPE = MediaType.get("application/connect+json");
    private static final int MAX_FRAME_BYTES = 8 * 1024 * 1024;
    private final CubeSandboxProperties options;
    private final OkHttpClient client = new OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build();
    private final Set<CubeSession> sessions = ConcurrentHashMap.newKeySet();
    public CubeSandboxProvider(CubeSandboxProperties options) { this.options = options; }
    @Override public String id() { return "cubesandbox"; }
    @Override public void validate(ExecutionProperties.SandboxSettings settings) {
        settings.validate();
        if (options.user() == null || !options.user().matches("[a-zA-Z0-9_-]+")) throw new IllegalArgumentException("Invalid CubeSandbox user");
        if (!Set.of("http", "https").contains(options.scheme())) throw new IllegalArgumentException("Invalid CubeSandbox scheme");
        dataEndpoint("validation", options.domain());
    }
    @Override public SandboxSession create(ExecutionProperties.SandboxSettings settings) throws Exception {
        validate(settings);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("templateID", settings.environment()); payload.put("timeout", settings.ttl().toSeconds());
        payload.put("cpu", settings.cpu()); payload.put("memory", settings.memoryMiB());
        if (settings.env() != null) payload.put("envVars", settings.env());
        var request = control(settings, "/sandboxes").post(RequestBody.create(JSON.writeValueAsBytes(payload), JSON_TYPE)).build();
        JsonNode data;
        try (var response = http(settings.requestTimeout()).newCall(request).execute()) {
            check(response, "create"); data = JSON.readTree(read(response, 1024 * 1024));
        }
        String id = data.path("sandboxID").asText();
        if (!id.matches("[A-Za-z0-9_-]+")) throw new IOException("CubeSandbox create response has no valid sandboxID");
        CubeSession session = new CubeSession(id, data, settings);
        sessions.add(session);
        return session;
    }
    private OkHttpClient http(Duration timeout) {
        return client.newBuilder().connectTimeout(Math.min(30000, timeout.toMillis()), TimeUnit.MILLISECONDS)
                .readTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS).callTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS).build();
    }
    private Request.Builder control(ExecutionProperties.SandboxSettings settings, String path) {
        String base = settings.endpoint().toString().replaceAll("/+$", "");
        var request = new Request.Builder().url(base + path);
        if (settings.apiKey() != null && !settings.apiKey().isBlank()) request.header("Authorization", "Bearer " + settings.apiKey());
        return request;
    }
    private String dataEndpoint(String id, String domain) {
        String template = options.dataPlaneUrl();
        String url = template == null || template.isBlank() ? options.scheme() + "://49983-" + id + "." + domain
                : template.replace("{sandboxId}", id).replace("{port}", "49983").replace("{domain}", domain);
        URI uri;
        try { uri = URI.create(url); } catch (IllegalArgumentException e) { throw new IllegalArgumentException("Invalid CubeSandbox data-plane-url", e); }
        if (!Set.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getFragment() != null || uri.getQuery() != null || url.contains("{"))
            throw new IllegalArgumentException("Invalid CubeSandbox data-plane-url/domain");
        return url.replaceAll("/+$", "");
    }
    private static void check(Response response, String operation) throws IOException {
        if (!response.isSuccessful()) throw new IOException("CubeSandbox " + operation + " failed: HTTP " + response.code());
    }
    private static byte[] read(Response response, int limit) throws IOException {
        if (response.body() == null) throw new IOException("Missing CubeSandbox response body");
        byte[] bytes = response.body().byteStream().readNBytes(limit + 1);
        if (bytes.length > limit) throw new IOException("CubeSandbox response exceeds configured size limit");
        return bytes;
    }
    private final class CubeSession implements SandboxSession {
        private final String id;
        private final JsonNode metadata;
        private final ExecutionProperties.SandboxSettings settings;
        private final Set<Call> calls = ConcurrentHashMap.newKeySet();
        private final AtomicBoolean closed = new AtomicBoolean();
        CubeSession(String id, JsonNode metadata, ExecutionProperties.SandboxSettings settings) {
            this.id = id; this.metadata = metadata; this.settings = settings;
        }
        @Override public String id() { return id; }
        private Request.Builder data(String path) {
            if (closed.get()) throw new IllegalStateException("Sandbox session is closed");
            String domain = metadata.path("domain").asText(options.domain());
            var request = new Request.Builder().url(dataEndpoint(id, domain) + path);
            String token = metadata.path("envdAccessToken").asText("");
            if (!token.isBlank()) request.header("X-Access-Token", token);
            String traffic = metadata.path("trafficAccessToken").asText("");
            if (!traffic.isBlank()) request.header("e2b-traffic-access-token", traffic).header("cube-traffic-access-token", traffic);
            return request;
        }
        private Call call(Request request, Duration timeout) {
            Call call = http(timeout).newCall(request); calls.add(call);
            if (closed.get()) { call.cancel(); calls.remove(call); throw new IllegalStateException("Sandbox session is closed"); }
            return call;
        }
        @Override public CommandResult execute(String command, String cwd, Duration timeout, int maxOutputBytes) throws Exception {
            if (timeout == null || timeout.isNegative() || timeout.isZero()) throw new IllegalArgumentException("Command timeout must be positive");
            Map<String, Object> process = new LinkedHashMap<>();
            process.put("cmd", "/bin/bash"); process.put("args", List.of("-l", "-c", command));
            if (cwd != null) process.put("cwd", cwd);
            process.put("envs", settings.env() == null ? Map.of() : settings.env());
            byte[] payload = JSON.writeValueAsBytes(Map.of("process", process, "stdin", false));
            var encoded = new ByteArrayOutputStream();
            try (var frame = new DataOutputStream(encoded)) { frame.writeByte(0); frame.writeInt(payload.length); frame.write(payload); }
            var request = data("/process.Process/Start").header("Connect-Protocol-Version", "1")
                    .header("Connect-Content-Encoding", "identity").header("Connect-Timeout-Ms", Long.toString(timeout.toMillis()))
                    .header("Authorization", "Basic " + Base64.getEncoder().encodeToString((options.user() + ":").getBytes(StandardCharsets.UTF_8)))
                    .post(RequestBody.create(encoded.toByteArray(), CONNECT_TYPE)).build();
            Call call = call(request, timeout.plusSeconds(2));
            try (var response = call.execute()) {
                check(response, "command");
                if (response.body() == null || response.body().contentType() == null
                        || !response.body().contentType().toString().startsWith("application/connect+json"))
                    throw new IOException("CubeSandbox returned a non-Connect response; check data-plane-url routing");
                return decode(response.body().byteStream(), maxOutputBytes);
            } finally { calls.remove(call); }
        }
        @Override public byte[] download(String path, int maxBytes) throws Exception {
            Call call = call(data(filePath(path)).get().build(), settings.requestTimeout());
            try (var response = call.execute()) { check(response, "download"); return read(response, maxBytes); }
            finally { calls.remove(call); }
        }
        @Override public void upload(String path, byte[] bytes) throws Exception {
            if (bytes.length > settings.maxTransferBytes()) throw new IOException("Upload exceeds max-transfer-bytes");
            var request = data(filePath(path)).post(RequestBody.create(bytes, MediaType.get("application/octet-stream"))).build();
            Call call = call(request, settings.requestTimeout());
            try (var response = call.execute()) {
                if (response.isSuccessful()) return;
                // Older envd versions accept multipart only. Do not repeat auth/5xx failures.
                if (response.code() != 400 && response.code() != 415 && response.code() != 422) { check(response, "upload"); }
            } finally { calls.remove(call); }
            var multipart = new MultipartBody.Builder().setType(MultipartBody.FORM)
                    .addFormDataPart("file", path, RequestBody.create(bytes, MediaType.get("application/octet-stream"))).build();
            Call fallback = call(data(filePath(path)).post(multipart).build(), settings.requestTimeout());
            try (var response = fallback.execute()) { check(response, "upload"); }
            finally { calls.remove(fallback); }
        }
        private String filePath(String path) {
            if (!path.startsWith("/") || path.indexOf(0) >= 0) throw new IllegalArgumentException("File path must be absolute");
            return "/files?path=" + URLEncoder.encode(path, StandardCharsets.UTF_8) + "&username=" + URLEncoder.encode(options.user(), StandardCharsets.UTF_8);
        }
        @Override public void close() throws Exception {
            if (!closed.compareAndSet(false, true)) return;
            calls.forEach(Call::cancel);
            try {
                var request = control(settings, "/sandboxes/" + id).delete().build();
                try (var response = http(settings.requestTimeout()).newCall(request).execute()) {
                    if (response.code() != 404) check(response, "delete");
                }
            } finally { sessions.remove(this); }
        }
    }
    static SandboxSession.CommandResult decode(InputStream input, int limit) throws IOException {
        var stdout = new ByteArrayOutputStream(); var stderr = new ByteArrayOutputStream();
        boolean truncated = false; Integer exit = null;
        var stream = new DataInputStream(input);
        for (int flags; (flags = stream.read()) != -1;) {
            int size = stream.readInt();
            if (size < 0 || size > MAX_FRAME_BYTES) throw new IOException("Invalid CubeSandbox Connect frame length");
            byte[] bytes = stream.readNBytes(size);
            if (bytes.length != size) throw new EOFException("Incomplete CubeSandbox Connect frame");
            if ((flags & 1) != 0 || (flags & ~3) != 0) throw new IOException("Unsupported CubeSandbox Connect frame flags");
            JsonNode message = JSON.readTree(bytes);
            if ((flags & 2) != 0) {
                if (message.hasNonNull("error")) throw new IOException("CubeSandbox Connect stream reported an error");
                break;
            }
            JsonNode event = message.path("event");
            for (String channel : List.of("stdout", "stderr")) {
                String encoded = event.path("data").path(channel).asText("");
                if (!encoded.isEmpty()) {
                    byte[] data;
                    try { data = Base64.getDecoder().decode(encoded); } catch (IllegalArgumentException e) { throw new IOException("Invalid Connect output encoding", e); }
                    int keep = Math.min(data.length, Math.max(0, limit - stdout.size() - stderr.size()));
                    (channel.equals("stdout") ? stdout : stderr).write(data, 0, keep); truncated |= keep < data.length;
                }
            }
            JsonNode end = event.path("end");
            if (!end.isMissingNode() && !end.isNull()) {
                if (end.hasNonNull("error")) throw new IOException("CubeSandbox process reported an error");
                if (end.has("exitCode")) exit = end.get("exitCode").intValue();
                else if (end.has("exit_code")) exit = end.get("exit_code").intValue();
                else {
                    var match = java.util.regex.Pattern.compile("(?:exit status|exited with code)\\s+(-?\\d+)").matcher(end.path("status").asText());
                    if (match.find()) exit = Integer.parseInt(match.group(1));
                    else if (end.path("exited").asBoolean() || end.path("status").asText().equals("exited")) exit = 0;
                    else throw new IOException("CubeSandbox process ended without an exit code");
                }
            }
        }
        if (exit == null) throw new IOException("CubeSandbox stream ended without a process EndEvent");
        return new SandboxSession.CommandResult(exit, stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8), truncated);
    }
    @PreDestroy public void shutdown() {
        for (var session : List.copyOf(sessions)) {
            try { session.close(); } catch (Exception e) { org.slf4j.LoggerFactory.getLogger(getClass()).warn("CubeSandbox cleanup failed for an owned session", e); }
        }
        client.dispatcher().executorService().shutdown(); client.connectionPool().evictAll();
    }
}
