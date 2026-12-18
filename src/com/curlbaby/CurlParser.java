package com.curlbaby;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.UnaryOperator;

/**
 * Translates the common subset of curl's options into an {@link ApiRequest}.
 * Unsupported options are rejected rather than silently ignored.
 */
final class CurlParser {

    record Command(ApiRequest request, boolean followRedirects, String output) {
    }

    private static final String SHORT_WITH_VALUE = "XHduAebo";

    private final List<String> args;
    // Applied to values that are encoded here and so cannot be substituted later.
    private final UnaryOperator<String> resolve;
    private final Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final List<String> data = new ArrayList<>();
    private String method;
    private String url;
    private String output;
    private boolean follow;
    private boolean asQuery;
    private boolean head;
    private boolean json;
    private int next;

    private CurlParser(List<String> args, UnaryOperator<String> resolve) {
        this.args = args;
        this.resolve = resolve;
    }

    /** @param args the words following {@code curl} */
    static Command parse(List<String> args) {
        return parse(args, UnaryOperator.identity());
    }

    static Command parse(List<String> args, UnaryOperator<String> resolve) {
        return new CurlParser(args, resolve).parse();
    }

    private Command parse() {
        while (next < args.size()) {
            String arg = args.get(next++);
            if (arg.startsWith("--")) {
                option(arg, null);
            } else if (arg.length() > 1 && arg.startsWith("-")) {
                // Bundled flags (-sSL) and attached values (-XPOST).
                for (int i = 1; i < arg.length(); i++) {
                    char c = arg.charAt(i);
                    if (SHORT_WITH_VALUE.indexOf(c) >= 0) {
                        option("-" + c, i + 1 < arg.length() ? arg.substring(i + 1) : null);
                        break;
                    }
                    option("-" + c, null);
                }
            } else {
                setUrl(arg);
            }
        }
        return build();
    }

    private void option(String name, String attached) {
        switch (name) {
            case "-X", "--request" -> method = value(name, attached);
            case "-H", "--header" -> header(value(name, attached));
            case "-d", "--data", "--data-ascii" -> data.add(fileOrText(value(name, attached), true));
            case "--data-binary" -> data.add(fileOrText(value(name, attached), false));
            case "--data-raw" -> data.add(value(name, attached));
            case "--data-urlencode" -> data.add(urlEncode(resolve.apply(value(name, attached))));
            case "--json" -> {
                data.add(fileOrText(value(name, attached), false));
                json = true;
            }
            case "-u", "--user" -> headers.put("Authorization", "Basic " + Base64.getEncoder()
                    .encodeToString(resolve.apply(value(name, attached)).getBytes(StandardCharsets.UTF_8)));
            case "-A", "--user-agent" -> headers.put("User-Agent", value(name, attached));
            case "-e", "--referer" -> headers.put("Referer", value(name, attached));
            case "-b", "--cookie" -> headers.put("Cookie", value(name, attached));
            case "--url" -> setUrl(value(name, attached));
            case "-o", "--output" -> output = value(name, attached);
            case "-L", "--location" -> follow = true;
            case "-G", "--get" -> asQuery = true;
            case "-I", "--head" -> head = true;
            // Output-style flags: the response is always shown in full.
            case "-s", "--silent", "-S", "--show-error", "-i", "--include", "-v", "--verbose" -> {
            }
            default -> throw new IllegalArgumentException("Unsupported curl option: " + name);
        }
    }

    private String value(String name, String attached) {
        if (attached != null) {
            return attached;
        }
        if (next >= args.size()) {
            throw new IllegalArgumentException("Option " + name + " needs a value");
        }
        return args.get(next++);
    }

    private void setUrl(String value) {
        if (url != null) {
            throw new IllegalArgumentException("Only one URL is supported");
        }
        url = value;
    }

    private void header(String header) {
        int colon = header.indexOf(':');
        if (colon <= 0) {
            throw new IllegalArgumentException("Invalid header: " + header);
        }
        headers.put(header.substring(0, colon).trim(), header.substring(colon + 1).trim());
    }

    private static String fileOrText(String value, boolean stripNewlines) {
        if (!value.startsWith("@")) {
            return value;
        }
        try {
            String content = Files.readString(Path.of(value.substring(1)));
            return stripNewlines ? content.replace("\r", "").replace("\n", "") : content;
        } catch (IOException e) {
            throw new IllegalArgumentException("Cannot read " + value.substring(1) + ": " + e);
        }
    }

    private static String urlEncode(String value) {
        int equals = value.indexOf('=');
        String encoded = URLEncoder.encode(value.substring(equals + 1), StandardCharsets.UTF_8);
        return equals > 0 ? value.substring(0, equals + 1) + encoded : encoded;
    }

    private Command build() {
        if (url == null) {
            throw new IllegalArgumentException("No URL given");
        }
        String body = data.isEmpty() ? null : String.join("&", data);
        if (asQuery && body != null) {
            url += (url.contains("?") ? "&" : "?") + body;
            body = null;
        }
        if (body != null) {
            headers.putIfAbsent("Content-Type",
                    json ? "application/json" : "application/x-www-form-urlencoded");
            if (json) {
                headers.putIfAbsent("Accept", "application/json");
            }
        }
        String verb = method != null ? method : head ? "HEAD" : body != null ? "POST" : "GET";
        return new Command(new ApiRequest(verb, url, headers, body), follow, output);
    }
}
