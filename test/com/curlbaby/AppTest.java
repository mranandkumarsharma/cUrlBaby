package com.curlbaby;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Drives the application against a local HTTP server and a temporary database. */
class AppTest {

    @TempDir
    Path dir;

    private HttpServer server;
    private String base;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private PrintStream original;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/echo", this::echo);
        server.createContext("/same", e -> redirect(e, 307, "/echo"));
        server.createContext("/see-other", e -> redirect(e, 303, "/echo"));
        // "localhost" is a different origin from 127.0.0.1.
        server.createContext("/cross",
                e -> redirect(e, 302, "http://localhost:" + server.getAddress().getPort() + "/echo"));
        server.createContext("/empty", e -> {
            e.sendResponseHeaders(404, -1);
            e.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        original = System.out;
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
    }

    @AfterEach
    void stop() {
        System.setOut(original);
        server.stop(0);
    }

    private void echo(HttpExchange e) throws IOException {
        String text = "method=" + e.getRequestMethod()
                + " auth=" + e.getRequestHeaders().getFirst("Authorization")
                + " x=" + e.getRequestHeaders().getFirst("X-Test")
                + " body=" + new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)
                + "\nsecond line";
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        e.sendResponseHeaders(200, bytes.length);
        try (OutputStream body = e.getResponseBody()) {
            body.write(bytes);
        }
    }

    private static void redirect(HttpExchange e, int status, String to) throws IOException {
        e.getRequestBody().readAllBytes();
        e.getResponseHeaders().add("Location", to);
        e.sendResponseHeaders(status, -1);
        e.close();
    }

    private String run(String script, boolean interactive) {
        out.reset();
        Console console = Console.of(new BufferedReader(new StringReader(script)), interactive);
        UIManager ui = new UIManager(false);
        try (ApiCollectionManager collections = new ApiCollectionManager(dir.resolve("test.db"))) {
            CurlBabyApp.run(console, ui, new CommandProcessor(console, ui, collections));
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    @Test
    void curlSendsARealRequest() {
        String output = run("curl -X PATCH -H 'X-Test: 1' -d '{\"a\": 2}' " + base + "/echo\n", false);
        assertTrue(output.contains("method=PATCH auth=null x=1 body={\"a\": 2}\nsecond line"), output);
    }

    @Test
    void redirectsKeepCredentialsOnlyOnTheSameOrigin() {
        assertTrue(run("curl -L -u a:b -d z " + base + "/same\n", false)
                .contains("method=POST auth=Basic YTpi x=null body=z"));
        assertTrue(run("curl -L -u a:b " + base + "/cross\n", false).contains("auth=null"));
        assertTrue(run("curl -L -X PUT -d z " + base + "/see-other\n", false)
                .contains("method=GET auth=null x=null body=\n"));
        assertFalse(run("curl " + base + "/same\n", false).contains("method="));
    }

    @Test
    void variablesFollowTheActiveEnvironment() {
        String output = run(String.join("\n",
                "var set base " + base,
                "var set api_token s3cret",
                "var set pw {{base}}$1",
                "var list",
                "curl -u me:{{api_token}} -H X-Test:{{pw}} {{base}}/echo",
                "env use prod",
                "get {{base}}/echo",
                "env use default",
                "get {{base}}/echo") + "\n", false);
        assertTrue(output.contains("api_token = ********"), output);
        assertTrue(output.contains("auth=Basic bWU6czNjcmV0 x={{base}}$1"), output);
        assertTrue(output.contains("not set in environment 'prod'"), output);
        assertTrue(output.contains("Executing: [GET] {{base}}/echo"), output);
        assertTrue(output.contains("method=GET"), output);
    }

    @Test
    void savedRequestsKeepPlaceholders() {
        String output = run(String.join("\n", "var set base " + base, "group create g", "",
                "api save g ping", "GET", "{{base}}/echo", "n", "", "api show 1",
                "var set base http://127.0.0.1:1", "run 1") + "\n", true);
        assertTrue(output.contains("URL: {{base}}/echo"), output);
        assertTrue(output.contains("Request failed"), output);
    }

    /** Runs one command as the command line would; returns {stdout, "true" if it failed}. */
    private String[] once(String... args) {
        out.reset();
        UIManager ui = new UIManager(false, true);
        Console console = Console.of(new BufferedReader(new StringReader("")), false);
        try (ApiCollectionManager collections = new ApiCollectionManager(dir.resolve("test.db"))) {
            new CommandProcessor(console, ui, collections).processArguments(java.util.List.of(args));
        }
        return new String[] {out.toString(StandardCharsets.UTF_8), String.valueOf(ui.failed())};
    }

    @Test
    void oneShotPrintsOnlyTheBodyAndReportsFailure() {
        String[] ok = once("curl", "-H", "X-Test: two words", "-d", "{\"a\": \"b c\"}", base + "/echo");
        assertEquals("method=POST auth=null x=two words body={\"a\": \"b c\"}\nsecond line"
                + System.lineSeparator(), ok[0]);
        assertEquals("false", ok[1]);
        assertEquals("true", once("get", base + "/empty")[1]);
        assertEquals("true", once("bogus")[1]);
        assertEquals("false", once("group", "create", "My APIs", "for tests")[1]);
        assertTrue(once("group", "list")[0].contains("My APIs - for tests"));
    }

    @Test
    void errorsDoNotEndTheSession() {
        String output = run("get " + base + "/empty\nbogus\ncurl -k x\nset timeout -1\nrun 99\n"
                + "json format {oops\nget http://127.0.0.1:1\nget " + base + "/echo\n", false);
        assertTrue(output.contains("Status: 404"), output);
        assertTrue(output.contains("Unsupported curl option"), output);
        assertTrue(output.contains("Request failed"), output);
        assertTrue(output.contains("method=GET"), output);
        assertFalse(output.contains("Unexpected error"), output);
    }

    @Test
    void savesRunsAndDeletesRequests() {
        String output = run(String.join("\n",
                "group create \"My APIs\" demo",
                "api save \"My APIs\" echo call",
                "post", base + "/echo", "y", "X-Test", "a,\"b\"", "n", "payload", "a description",
                "run 1",
                "group delete \"My APIs\"", "y",
                "run 1") + "\n", true);
        assertTrue(output.contains("API request saved: echo call"), output);
        assertTrue(output.contains("method=POST auth=null x=a,\"b\" body=payload"), output);
        assertTrue(output.contains("API request not found: 1"), output);
    }

    @Test
    void offersToSaveAnInteractiveRequest() {
        String output = run("get " + base + "/echo\ny\nping\n1\nweb\n\n\napi list web\n", true);
        assertTrue(output.contains("[GET] ping"), output);
    }

    @Test
    void historyHoldsCommandsButNotAnswers() {
        Console console = Console.of(new BufferedReader(new StringReader("help\nsecret\n")), false);
        assertEquals("help", console.readCommand(""));
        assertEquals("secret", console.ask("token?"));
        assertNull(console.readCommand(""));
        assertEquals(java.util.List.of("help"), console.history());
    }

    @Test
    void defaultHeadersMayContainCommas() {
        String output = run("set headers X-Test:a, b,Authorization: t\nget " + base + "/echo\n", false);
        assertTrue(output.contains("auth=t x=a, b"), output);
        assertEquals(Map.of(), ApiCollectionManager.parseHeaders(null));
    }
}
