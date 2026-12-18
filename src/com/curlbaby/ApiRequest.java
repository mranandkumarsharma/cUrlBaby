package com.curlbaby;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/** An HTTP request. Header names are case-insensitive; body may be null. */
record ApiRequest(String method, String url, Map<String, String> headers, String body) {

    ApiRequest {
        TreeMap<String, String> copy = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        copy.putAll(headers);
        headers = Collections.unmodifiableMap(copy);
        if (body != null && body.isEmpty()) {
            body = null;
        }
    }
}
