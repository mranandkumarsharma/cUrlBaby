package com.curlbaby;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.TreeMap;

/** Reads and writes Postman Collection v2.1 JSON. */
final class PostmanFormat {

    record Entry(String name, ApiRequest request, String description, List<Assertion> assertions,
            List<Capture> captures) {
    }

    record Collection(String name, List<Entry> entries, List<String> warnings) {
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String SCHEMA =
            "https://schema.getpostman.com/json/collection/v2.1.0/collection.json";
    // Not part of Postman's schema; lets assertions survive a round trip.
    private static final String EXPECT = "x-curlbaby-expect";
    private static final String CAPTURE = "x-curlbaby-capture";

    private PostmanFormat() {
    }

    static String write(String name, List<Entry> entries) throws IOException {
        ObjectNode root = MAPPER.createObjectNode();
        root.putObject("info").put("name", name).put("schema", SCHEMA);
        ArrayNode items = root.putArray("item");
        for (Entry entry : entries) {
            ObjectNode item = items.addObject().put("name", entry.name());
            ObjectNode request = item.putObject("request").put("method", entry.request().method());
            ArrayNode headers = request.putArray("header");
            entry.request().headers().forEach(
                    (key, value) -> headers.addObject().put("key", key).put("value", value));
            request.putObject("url").put("raw", entry.request().url());
            if (entry.request().body() != null) {
                request.putObject("body").put("mode", "raw").put("raw", entry.request().body());
            }
            if (entry.description() != null && !entry.description().isEmpty()) {
                request.put("description", entry.description());
            }
            if (!entry.assertions().isEmpty()) {
                ArrayNode expect = item.putArray(EXPECT);
                entry.assertions().forEach(
                        a -> expect.addObject().put("kind", a.kind()).put("expected", a.expected()));
            }
            if (!entry.captures().isEmpty()) {
                ArrayNode capture = item.putArray(CAPTURE);
                entry.captures().forEach(c -> capture.addObject()
                        .put("variable", c.variable()).put("source", c.source()).put("path", c.path()));
            }
        }
        return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n";
    }

    static Collection read(String json) throws IOException {
        JsonNode root = MAPPER.readTree(json);
        String name = root == null ? "" : root.path("info").path("name").asText("");
        if (name.isBlank() || !root.path("item").isArray()) {
            throw new IllegalArgumentException("Not a Postman collection (v2.x)");
        }
        List<Entry> entries = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (root.has("variable")) {
            warnings.add("Collection variables were not imported; add them with 'var set'");
        }
        if (root.has("auth")) {
            warnings.add("Collection-level authorization was not imported");
        }
        items(root.path("item"), "", entries, warnings);
        return new Collection(name, entries, warnings);
    }

    private static void items(JsonNode items, String folder, List<Entry> entries, List<String> warnings) {
        for (JsonNode item : items) {
            String name = folder + item.path("name").asText("unnamed");
            if (item.has("item")) {
                items(item.path("item"), name + " / ", entries, warnings);
                continue;
            }
            JsonNode request = item.path("request");
            String url = request.isTextual() ? request.asText()
                    : request.path("url").isTextual() ? request.path("url").asText()
                    : request.path("url").path("raw").asText("");
            if (url.isEmpty()) {
                warnings.add("Skipped '" + name + "': no URL");
                continue;
            }
            Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (JsonNode header : request.path("header")) {
                if (!header.path("disabled").asBoolean()) {
                    headers.put(header.path("key").asText(), header.path("value").asText());
                }
            }
            authorization(request.path("auth"), headers, name, warnings);
            String body = body(request.path("body"), headers, name, warnings);
            List<Assertion> assertions = new ArrayList<>();
            for (JsonNode expect : item.path(EXPECT)) {
                assertions.add(new Assertion(expect.path("kind").asText(), expect.path("expected").asText()));
            }
            List<Capture> captures = new ArrayList<>();
            for (JsonNode capture : item.path(CAPTURE)) {
                captures.add(new Capture(capture.path("variable").asText(), capture.path("source").asText(),
                        capture.path("path").asText()));
            }
            entries.add(new Entry(name,
                    new ApiRequest(request.path("method").asText("GET").toUpperCase(), url, headers, body),
                    request.path("description").asText(""), assertions, captures));
        }
    }

    private static String field(JsonNode pairs, String key) {
        for (JsonNode pair : pairs) {
            if (pair.path("key").asText().equals(key)) {
                return pair.path("value").asText();
            }
        }
        return "";
    }

    private static void authorization(JsonNode auth, Map<String, String> headers, String name,
            List<String> warnings) {
        String type = auth.path("type").asText("noauth");
        switch (type) {
            case "noauth" -> {
            }
            case "bearer" -> headers.put("Authorization", "Bearer " + field(auth.path("bearer"), "token"));
            case "basic" -> {
                String pair = field(auth.path("basic"), "username") + ":" + field(auth.path("basic"), "password");
                if (pair.contains("{{")) {
                    warnings.add("'" + name + "': basic auth with variables was not imported");
                } else {
                    headers.put("Authorization", "Basic "
                            + Base64.getEncoder().encodeToString(pair.getBytes(StandardCharsets.UTF_8)));
                }
            }
            default -> warnings.add("'" + name + "': " + type + " authorization was not imported");
        }
    }

    private static String body(JsonNode body, Map<String, String> headers, String name,
            List<String> warnings) {
        String mode = body.path("mode").asText("");
        switch (mode) {
            case "" -> {
                return null;
            }
            case "raw" -> {
                return body.path("raw").asText();
            }
            case "urlencoded" -> {
                StringJoiner form = new StringJoiner("&");
                for (JsonNode pair : body.path("urlencoded")) {
                    if (!pair.path("disabled").asBoolean()) {
                        form.add(URLEncoder.encode(pair.path("key").asText(), StandardCharsets.UTF_8) + "="
                                + URLEncoder.encode(pair.path("value").asText(), StandardCharsets.UTF_8));
                    }
                }
                headers.putIfAbsent("Content-Type", "application/x-www-form-urlencoded");
                return form.toString();
            }
            default -> {
                warnings.add("'" + name + "': " + mode + " body was not imported");
                return null;
            }
        }
    }
}
