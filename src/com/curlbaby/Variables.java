package com.curlbaby;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Replaces {@code {{name}}} with the value from the active environment. */
class Variables {

    static final String NAME = "[A-Za-z_][A-Za-z0-9_.-]*";
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{(" + NAME + ")}}");

    private final ApiCollectionManager store;

    Variables(ApiCollectionManager store) {
        this.store = store;
    }

    /** Single pass: braces inside a variable's value are left as they are. */
    String apply(String text) {
        if (text == null || !text.contains("{{")) {
            return text; // no database access unless it is needed
        }
        String environment = store.activeEnvironment();
        Map<String, String> values = store.variables(environment);
        Matcher matcher = PLACEHOLDER.matcher(text);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            String value = values.get(matcher.group(1));
            if (value == null) {
                throw new IllegalArgumentException("Variable {{" + matcher.group(1)
                        + "}} is not set in environment '" + environment + "'");
            }
            matcher.appendReplacement(result, Matcher.quoteReplacement(value));
        }
        return matcher.appendTail(result).toString();
    }

    ApiRequest apply(ApiRequest request) {
        Map<String, String> headers = new LinkedHashMap<>();
        request.headers().forEach((name, value) -> headers.put(apply(name), apply(value)));
        return new ApiRequest(request.method(), apply(request.url()), headers, apply(request.body()));
    }
}
