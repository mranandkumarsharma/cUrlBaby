package com.curlbaby;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;

/**
 * Copies part of a response into a variable: a JSON path into the body
 * ({@code data.items[0].id}) or the name of a header.
 */
record Capture(String variable, String source, String path) {

    Capture {
        if (!variable.matches(Variables.NAME) || !(source.equals("body") || source.equals("header"))
                || path.isBlank()) {
            throw new IllegalArgumentException(
                    "A capture is '<variable> body <json.path>' or '<variable> header <name>'");
        }
    }

    String extract(Map<String, List<String>> headers, String body) {
        if (source.equals("header")) {
            return headers.entrySet().stream()
                    .filter(e -> e.getKey().equalsIgnoreCase(path))
                    .map(e -> e.getValue().get(0))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("No header '" + path + "' in the response"));
        }
        JsonNode node = new JsonFormatter().tree(body);
        for (String step : path.replaceAll("\\[(\\d+)]", ".$1").split("\\.")) {
            if (step.isEmpty()) {
                continue;
            }
            node = node.isArray() && step.matches("\\d{1,9}") ? node.get(Integer.parseInt(step)) : node.get(step);
            if (node == null) {
                break;
            }
        }
        if (node == null || node.isNull()) {
            throw new IllegalArgumentException("No value at '" + path + "' in the response body");
        }
        return node.isValueNode() ? node.asText() : node.toString();
    }

    @Override
    public String toString() {
        return variable + " from " + source + " " + path;
    }
}
