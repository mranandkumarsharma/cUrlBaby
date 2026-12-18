package com.curlbaby;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ParsingTest {

    private static CurlParser.Command curl(String line) {
        return CurlParser.parse(Tokenizer.split(line));
    }

    @Test
    void tokenizesLikeAShell() {
        assertEquals(List.of("a b", "{\"k\":1}", "", "c d"), Tokenizer.split("'a b' '{\"k\":1}' \"\" c\\ d"));
        assertThrows(IllegalArgumentException.class, () -> Tokenizer.split("'open"));
    }

    @Test
    void parsesCurlOptions() {
        CurlParser.Command command = curl("-sSL -XPUT -H 'Accept: a, b' -u me:pw -d a=1 -d b=2 example.com");
        ApiRequest request = command.request();
        assertTrue(command.followRedirects());
        assertEquals("PUT", request.method());
        assertEquals("a=1&b=2", request.body());
        assertEquals("a, b", request.headers().get("accept"));
        assertEquals("Basic bWU6cHc=", request.headers().get("Authorization"));
        assertEquals("application/x-www-form-urlencoded", request.headers().get("content-type"));
    }

    @Test
    void curlDefaultsMethodFromData() {
        assertEquals("GET", curl("x.test").request().method());
        assertEquals("POST", curl("--json {} x.test").request().method());
        assertEquals("HEAD", curl("-I x.test").request().method());
        ApiRequest get = curl("-G --data-urlencode 'q=a b' x.test").request();
        assertEquals("x.test?q=a+b", get.url());
        assertNull(get.body());
    }

    @Test
    void quotingRoundTrips() {
        for (String word : List.of("plain", "two words", "say \"hi\"", "back\\slash", "it's", "")) {
            assertEquals(List.of(word), Tokenizer.split(Tokenizer.quote(word)));
        }
    }

    @Test
    void rejectsWhatItCannotHonour() {
        for (String line : List.of("-k x.test", "-o out x.test", "a.test b.test", "-H", "-H bad x.test", "")) {
            assertThrows(IllegalArgumentException.class, () -> curl(line), line);
        }
    }

    @Test
    void formatsJsonWithoutChangingNumbers() {
        JsonFormatter json = new JsonFormatter();
        String text = "{\"a\":1.50,\"b\":12345678901234567890.123456789}";
        assertEquals(text, json.compactJson(text));
        assertFalse(json.isValidJson("{} trailing"));
        assertFalse(json.isValidJson(""));
    }

    @Test
    void readsStoredHeadersIncludingOldUnescapedOnes() {
        assertEquals(Map.of("If-Match", "\"abc\""),
                ApiCollectionManager.parseHeaders("{\"If-Match\": \"\"abc\"\"}"));
        assertEquals(Map.of("A", "x,y"), ApiCollectionManager.parseHeaders("{\"A\":\"x,y\"}"));
    }

    @Test
    void buildsSafeUris() {
        assertEquals("http://x.test/a%20b?q=%7B%7D",
                HttpRequestHandler.toUri("x.test/a b?q={}").toString());
        assertThrows(IllegalArgumentException.class, () -> HttpRequestHandler.toUri("ftp://x.test"));
        assertThrows(IllegalArgumentException.class, () -> HttpRequestHandler.toUri("file:///etc/passwd"));
    }
}
