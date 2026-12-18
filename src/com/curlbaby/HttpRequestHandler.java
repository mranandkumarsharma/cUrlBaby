package com.curlbaby;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

class HttpRequestHandler {

    record Response(int status, Map<String, List<String>> headers, byte[] bytes) {

        /** The body as text, in the charset the server declared (default UTF-8). */
        String body() {
            Charset charset = StandardCharsets.UTF_8;
            String type = headers.getOrDefault("content-type", List.of("")).get(0);
            int at = type.toLowerCase().indexOf("charset=");
            if (at >= 0) {
                try {
                    charset = Charset.forName(type.substring(at + 8).split(";")[0].replace("\"", "").trim());
                } catch (IllegalArgumentException ignored) {
                    // Unknown charset name: fall back to UTF-8.
                }
            }
            return new String(bytes, charset);
        }

        boolean truncated() {
            return bytes.length == MAX_BODY_BYTES;
        }
    }

    private static final int MAX_BODY_BYTES = 10 * 1024 * 1024;
    private static final int MAX_REDIRECTS = 10;

    private final UIManager ui;
    private final JsonFormatter json = new JsonFormatter();
    // Redirects are followed here so that credentials never reach another origin.
    private final HttpClient client = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(30))
            .build();
    private final Map<String, String> defaultHeaders = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private Duration timeout = Duration.ofSeconds(30);
    private final Variables variables;

    HttpRequestHandler(UIManager ui, Variables variables) {
        this.ui = ui;
        this.variables = variables;
    }

    void setTimeout(int seconds) {
        if (seconds <= 0) {
            throw new IllegalArgumentException("Timeout must be a positive number of seconds");
        }
        timeout = Duration.ofSeconds(seconds);
    }

    /** Accepts {@code Name:value,Other:value}, or {@code none} to clear. */
    void setDefaultHeaders(String headers) {
        if (headers.equalsIgnoreCase("none")) {
            defaultHeaders.clear();
            return;
        }
        Map<String, String> parsed = new LinkedHashMap<>();
        // Split only before "name:", so that values may contain commas.
        for (String pair : headers.split(",(?=\\s*[A-Za-z0-9-]+\\s*:)")) {
            int colon = pair.indexOf(':');
            if (colon <= 0) {
                throw new IllegalArgumentException("Invalid header: " + pair);
            }
            parsed.put(pair.substring(0, colon).trim(), pair.substring(colon + 1).trim());
        }
        defaultHeaders.putAll(parsed);
    }

    /** Adds the default scheme and escapes characters that URIs do not allow. */
    static URI toUri(String url) {
        String full = url.contains("://") ? url : "http://" + url;
        StringBuilder escaped = new StringBuilder();
        for (byte b : full.getBytes(StandardCharsets.UTF_8)) {
            if (b <= 32 || b == 127 || "\"<>\\^`{|}".indexOf(b) >= 0) {
                escaped.append(String.format("%%%02X", b & 0xFF));
            } else {
                escaped.append((char) b);
            }
        }
        URI uri = URI.create(escaped.toString());
        String scheme = uri.getScheme().toLowerCase();
        if (!(scheme.equals("http") || scheme.equals("https")) || uri.getHost() == null) {
            throw new IllegalArgumentException("Not a valid http(s) URL: " + url);
        }
        return uri;
    }

    Response send(ApiRequest request, boolean followRedirects) throws IOException, InterruptedException {
        Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        headers.put("User-Agent", "cUrlBaby/1.0");
        headers.putAll(defaultHeaders);
        headers.putAll(request.headers());

        URI uri = toUri(request.url());
        String method = request.method().toUpperCase();
        String body = request.body();
        for (int hop = 0;; hop++) {
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                    .timeout(timeout)
                    .method(method, body == null
                            ? HttpRequest.BodyPublishers.noBody()
                            : HttpRequest.BodyPublishers.ofString(body));
            headers.forEach(builder::header);

            HttpResponse<InputStream> response =
                    client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();
            String location = response.headers().firstValue("location").orElse(null);
            boolean redirect = location != null
                    && (status == 301 || status == 302 || status == 303 || status == 307 || status == 308);

            try (InputStream in = response.body()) {
                if (!followRedirects || !redirect || hop == MAX_REDIRECTS) {
                    return new Response(status, response.headers().map(), in.readNBytes(MAX_BODY_BYTES));
                }
            }
            URI target = toUri(uri.resolve(location).toString());
            if (!sameOrigin(uri, target)) {
                headers.remove("Authorization");
                headers.remove("Cookie");
                headers.remove("Proxy-Authorization");
            }
            if ((status == 303 && !method.equals("HEAD"))
                    || ((status == 301 || status == 302) && method.equals("POST"))) {
                method = "GET";
                body = null;
                headers.remove("Content-Type");
            }
            uri = target;
        }
    }

    private static boolean sameOrigin(URI a, URI b) {
        return a.getScheme().equalsIgnoreCase(b.getScheme())
                && a.getHost().equalsIgnoreCase(b.getHost())
                && a.getPort() == b.getPort();
    }

    /** Sends and prints a request. Returns null if it could not be completed. */
    Response execute(ApiRequest request, boolean followRedirects) {
        return execute(request, followRedirects, null);
    }

    /** With an output file, the body is saved there instead of being printed. */
    Response execute(ApiRequest request, boolean followRedirects, Path output) {
        // Only the template is printed here, so variable values are not echoed.
        ui.info("Executing: [" + request.method() + "] " + request.url());
        try {
            ApiRequest resolved = variables.apply(request);
            long start = System.nanoTime();
            Response response = send(resolved, followRedirects);
            long millis = (System.nanoTime() - start) / 1_000_000;
            ui.status(response.status());
            ui.info("Time: " + millis + " ms, size: " + response.bytes().length + " bytes");
            ui.section("📨 Response Headers:");
            response.headers().forEach((name, values) -> {
                if (!name.startsWith(":")) {
                    ui.notes().println("  " + name + ": " + String.join(", ", values));
                }
            });
            if (output != null) {
                save(response, output);
            } else {
                ui.section("📄 Response Body:");
                System.out.println(json.isValidJson(response.body())
                        ? json.formatJson(response.body())
                        : response.body());
                if (response.truncated()) {
                    ui.warning("Body truncated at 10 MB");
                }
            }
            return response;
        } catch (IOException e) {
            String reason = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            ui.error("Request failed: " + reason);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            ui.error("Request interrupted");
        }
        return null;
    }

    private void save(Response response, Path output) throws IOException {
        if (response.truncated()) {
            ui.error("Response is larger than 10 MB; not saved");
            return;
        }
        Files.write(output, response.bytes());
        ui.success("Saved to " + output);
    }
}
