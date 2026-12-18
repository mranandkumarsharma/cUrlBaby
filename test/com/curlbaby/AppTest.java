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
import java.nio.file.Files;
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
        server.createContext("/login", e -> {
            byte[] bytes = "{\"data\":{\"users\":[{\"token\":\"T-123\",\"id\":7}]},\"none\":null}"
                    .getBytes(StandardCharsets.UTF_8);
            e.getResponseHeaders().add("X-Session", "S-9");
            e.sendResponseHeaders(200, bytes.length);
            try (OutputStream body = e.getResponseBody()) {
                body.write(bytes);
            }
        });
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
    void savesResponseBodiesExactly() throws IOException {
        Path file = dir.resolve("body.txt");
        String output = run("curl -o '" + file + "' " + base + "/echo\n", false);
        assertFalse(output.contains("second line"), output);
        assertEquals("method=GET auth=null x=null body=\nsecond line", Files.readString(file));
    }

    @Test
    void testsAGroupAgainstItsExpectations() {
        run("group create g\n", false);
        run("api save g ok\nGET\n" + base + "/echo\nn\n\n"
                + "api save g missing\nGET\n" + base + "/empty\nn\n\n", true);
        assertTrue(run("test g\n", false).contains("FAIL  missing: status 404"));
        String output = run("api expect 2 status 404\napi expect 1 contains second line\n"
                + "api expect 1 status 200\ntest g\n", false);
        assertTrue(output.contains("2 passed, 0 failed"), output);
        assertTrue(run("api expect 1 contains nope\ntest g\n", false).contains("FAIL  ok: expected contains nope"));
        assertTrue(run("api expect 1 bogus x\n", false).contains("Expectation must be"));
    }

    @Test
    void editsASavedRequest() {
        run("group create g\n", false);
        run("api save g old\nGET\n" + base + "/empty\nn\n\n", true);
        String output = run("api edit 1\nnew\nput\n" + base + "/echo\ny\ny\nX-Test\n7\nn\ny\nhello\n\nrun 1\n", true);
        assertTrue(output.contains("method=PUT auth=null x=7 body=hello"), output);
        output = run("api edit 1\n\n\n\nn\nn\nd\napi show 1\n", true);
        assertTrue(output.contains("Name: new") && output.contains("Header: X-Test: 7"), output);
    }

    @Test
    void secretsAreEncryptedAtRestAndMasked() throws IOException {
        String output = run("var set api_token TOPSECRET1\ngroup create g\n"
                + "set timeout 5\n", false);
        run("api save g s\nGET\n" + base + "/echo\ny\nAuthorization\nTOPSECRET2\nn\n\n", true);
        String database = Files.readString(dir.resolve("test.db"), StandardCharsets.ISO_8859_1);
        assertFalse(database.contains("TOPSECRET"), output);
        output = run("var list\napi show 1\nrun 1\ncurl -H X-Test:{{api_token}} " + base + "/echo\n", false);
        assertTrue(output.contains("Header: Authorization: ********"), output);
        assertTrue(output.contains("auth=TOPSECRET2"), output);
        assertTrue(output.contains("x=TOPSECRET1"), output);
        Files.write(dir.resolve(".curlbaby.key"), new byte[32]);
        assertTrue(run("run 1\n", false).contains("Cannot decrypt"));
    }

    @Test
    void credentialsAreNotWrittenToHistory() throws IOException {
        Path history = dir.resolve("history");
        Files.writeString(history, "help\nvar set api_token abc\ncurl -u a:b x\n"
                + "curl -H 'Authorization: t' x\nset headers Cookie:1\nvar set base u\n");
        Console.of(new BufferedReader(new StringReader("")), false, history).saveHistory();
        assertEquals(java.util.List.of("help", "var set base u"), Files.readAllLines(history));
    }

    @Test
    void exportsAndImportsPostmanCollections() throws IOException {
        Path file = dir.resolve("out.json");
        run("group create g\n", false);
        run("api save g one\nPOST\n{{base}}/echo\ny\nX-Test\n1\nn\npayload\nabout\n"
                + "api expect 1 status 200\nexport g '" + file + "'\n", true);
        String output = run("export g '" + file + "'\nimport '" + file + "' copy\nvar set base " + base
                + "\ntest copy\nimport '" + file + "' copy\n", false);
        assertTrue(output.contains("File already exists"), output);
        assertTrue(output.contains("PASS  one"), output);
        assertTrue(output.contains("Group already exists"), output);

        Path postman = dir.resolve("postman.json");
        Files.writeString(postman, """
                {"info":{"name":"P"},"item":[{"name":"folder","item":[{"name":"r","request":{
                  "method":"post","url":{"raw":"%s/echo"},
                  "header":[{"key":"X-Test","value":"no","disabled":true}],
                  "auth":{"type":"bearer","bearer":[{"key":"token","value":"T"}]},
                  "body":{"mode":"urlencoded","urlencoded":[{"key":"a b","value":"c&d"}]}}}]},
                  {"name":"nourl","request":{}}]}""".formatted(base));
        output = run("import '" + postman + "'\ngroup show P\nrun 3\n", false);
        assertTrue(output.contains("Skipped 'nourl'"), output);
        assertTrue(output.contains("folder / r"), output);
        assertTrue(output.contains("auth=Bearer T x=null body=a+b=c%26d"), output);
        Files.writeString(postman, "{}");
        assertTrue(run("import '" + postman + "'\n", false).contains("Not a Postman collection"));
    }

    private void loginThenUse() {
        run("group create g\n", false);
        run("api save g 1-login\nGET\n" + base + "/login\nn\n\n"
                + "api save g 2-use\nGET\n" + base + "/echo\ny\nAuthorization\nBearer {{token}}\n"
                + "y\nX-Test\n{{session}}-{{user}}\nn\n\n", true);
        run("api capture 1 token body data.users[0].token\napi capture 1 user body data.users.0.id\n"
                + "api capture 1 session header x-session\napi expect 2 contains Bearer {{token}}\n", false);
    }

    @Test
    void capturedValuesFlowIntoLaterRequests() {
        loginThenUse();
        String output = run("test g\nvar list\n", false);
        assertTrue(output.contains("2 passed, 0 failed"), output);
        assertTrue(output.contains("token = ********"), output);
        assertFalse(output.contains("T-123"), output);
        output = run("var unset token\nrun 1\nrun 2\n", false);
        assertTrue(output.contains("auth=Bearer T-123 x=S-9-7"), output);
    }

    @Test
    void aMissingCaptureFailsTheTest() {
        loginThenUse();
        for (String path : new String[] {"data.users[3].token", "none", "data.nope"}) {
            String output = run("api capture 1 token body " + path + "\ntest g\n", false);
            assertTrue(output.contains("FAIL  1-login: No value at '" + path), output);
        }
        assertTrue(run("api capture 1 t cookie x\n", false).contains("A capture is"));
        String output = run("api capture 1 clear\napi show 1\n", false);
        assertFalse(output.contains("Capture:"), output);
    }

    @Test
    void capturesSurviveExportAndImport() {
        loginThenUse();
        Path file = dir.resolve("c.json");
        String output = run("export g '" + file + "'\nimport '" + file + "' copy\ntest copy\n", false);
        assertTrue(output.contains("2 passed, 0 failed"), output);
    }

    /** Runs a script with a stand-in editor that replaces the file's text. */
    private String runWithEditor(String script, java.util.Deque<String> edits, java.util.List<String> seen) {
        out.reset();
        Console console = Console.of(new BufferedReader(new StringReader(script)), true);
        console.setEditor(file -> {
            try {
                seen.add(Files.exists(file) ? Files.readString(file) : "");
                Files.writeString(file, edits.removeFirst());
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        UIManager ui = new UIManager(false);
        try (ApiCollectionManager collections = new ApiCollectionManager(dir.resolve("test.db"))) {
            CurlBabyApp.run(console, ui, new CommandProcessor(console, ui, collections));
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    @Test
    void editorStartsWithTheCurrentBodyAndOffersToFixBadJson() {
        run("group create g\n", false);
        run("api save g p\nPOST\n" + base + "/echo\nn\n{\"a\":1}\n\n", true);
        java.util.List<String> seen = new java.util.ArrayList<>();
        String output = runWithEditor("api edit 1\n\n\n\nn\ny\njson\ny\n\nrun 1\n",
                new java.util.ArrayDeque<>(java.util.List.of("{oops\n", "{\"a\": 2}\n")), seen);
        assertEquals("{\n  \"a\" : 1\n}\n", seen.get(0).replace("\r", ""));
        assertEquals("{oops\n", seen.get(1));
        assertTrue(output.contains("body={\"a\": 2}"), output);
    }

    @Test
    void editCommandChangesAFile() throws IOException {
        Path file = dir.resolve("my body.json");
        runWithEditor("edit '" + file + "'\n",
                new java.util.ArrayDeque<>(java.util.List.of("new text\n")), new java.util.ArrayList<>());
        assertEquals("new text\n", Files.readString(file));
        assertTrue(run("edit x\n", false).contains("needs an interactive terminal"));
    }

    @Test
    void completesCommandsAndStoredNames() {
        run("group create \"My APIs\" d\ngroup create web d\nvar set base u\nenv use prod\n"
                + "var set host h\n", false);
        try (ApiCollectionManager store = new ApiCollectionManager(dir.resolve("test.db"))) {
            Completion completion = new Completion(store);
            assertTrue(completion.options(java.util.List.of(), "").contains("group"));
            assertTrue(completion.options(java.util.List.of("api"), "").contains("capture"));
            assertEquals(java.util.List.of("\"My APIs\"", "web"),
                    completion.options(java.util.List.of("test"), ""));
            assertEquals(java.util.List.of("\"My APIs\"", "web"),
                    completion.options(java.util.List.of("api", "save"), ""));
            assertEquals(java.util.List.of("default", "prod"),
                    completion.options(java.util.List.of("env", "use"), ""));
            assertEquals(java.util.List.of("host"), completion.options(java.util.List.of("var", "unset"), ""));
            assertEquals(java.util.List.of("http://{{host}}"),
                    completion.options(java.util.List.of("get"), "http://{{ho"));
            assertEquals(java.util.List.of(), completion.options(java.util.List.of("get"), ""));
        }
        assertTrue(Completion.wantsFile(java.util.List.of("edit"), ""));
        assertTrue(Completion.wantsFile(java.util.List.of("run", "1", "-o"), ""));
        assertFalse(Completion.wantsFile(java.util.List.of("export"), ""));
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
