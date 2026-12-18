package com.curlbaby;

import com.curlbaby.ApiCollectionManager.Group;
import com.curlbaby.ApiCollectionManager.SavedRequest;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The {@code group}, {@code api} and {@code run} commands. */
class ApiCollectionCommands {

    private final ApiCollectionManager collections;
    private final Console console;
    private final UIManager ui;
    private final HttpRequestHandler http;
    private final TextEditor editor;

    private final Variables variables;

    ApiCollectionCommands(ApiCollectionManager collections, Console console, UIManager ui,
            HttpRequestHandler http, Variables variables) {
        this.variables = variables;
        this.collections = collections;
        this.console = console;
        this.ui = ui;
        this.http = http;
        this.editor = new TextEditor(console, ui);
    }

    void group(String argument) {
        String[] parts = argument.split("\\s+", 2);
        String rest = parts.length > 1 ? parts[1].trim() : "";
        switch (parts[0].toLowerCase()) {
            case "", "list" -> listGroups();
            case "create" -> createGroup(rest);
            case "show" -> showGroup(Tokenizer.unquote(rest));
            case "rename" -> renameGroup(rest);
            case "delete" -> deleteGroup(rest);
            default -> ui.error("Usage: group <create|list|show|rename|delete>");
        }
    }

    void api(String argument) {
        String[] parts = argument.split("\\s+", 2);
        String rest = parts.length > 1 ? parts[1].trim() : "";
        switch (parts[0].toLowerCase()) {
            case "save" -> saveApi(rest);
            case "list" -> showGroup(Tokenizer.unquote(rest));
            case "show" -> showApi(rest);
            case "edit" -> editApi(rest);
            case "expect" -> expect(rest);
            case "capture" -> capture(rest);
            case "delete" -> deleteApi(rest);
            default -> ui.error("Usage: api <save|list|show|edit|expect|capture|delete>");
        }
    }

    void run(String argument) {
        List<String> words = Tokenizer.split(argument);
        boolean toFile = words.size() == 3 && words.get(1).equals("-o");
        if (words.size() != 1 && !toFile) {
            ui.error("Usage: run <id> [-o <file>]");
            return;
        }
        SavedRequest saved = requireRequest(words.get(0));
        ui.info("Running saved request: " + saved.name());
        HttpRequestHandler.Response response =
                http.execute(saved.request(), true, toFile ? Path.of(words.get(2)) : null);
        if (response != null && response.status() < 400) {
            capture(saved, response);
        }
    }

    /** Runs every request in a group. Without expectations, a status below 400 passes. */
    void test(String argument) {
        Group group = requireGroup(Tokenizer.unquote(argument));
        List<SavedRequest> requests = collections.requestsIn(group.id());
        int failures = 0;
        for (SavedRequest saved : requests) {
            String problem = check(saved);
            if (problem == null) {
                System.out.println("PASS  " + saved.name());
            } else {
                failures++;
                System.out.println("FAIL  " + saved.name() + ": " + problem);
            }
        }
        String summary = (requests.size() - failures) + " passed, " + failures + " failed";
        if (failures > 0 || requests.isEmpty()) {
            ui.error(summary);
        } else {
            ui.success(summary);
        }
    }

    /** Returns why the request failed, or null if it passed. */
    private String check(SavedRequest saved) {
        try {
            HttpRequestHandler.Response response = http.send(variables.apply(saved.request()), true);
            List<Assertion> expected = collections.assertions(saved.id());
            if (expected.isEmpty() && response.status() >= 400) {
                return "status " + response.status();
            }
            for (Assertion assertion : expected) {
                Assertion resolved = new Assertion(assertion.kind(), variables.apply(assertion.expected()));
                if (!resolved.passes(response.status(), response.body())) {
                    return "expected " + assertion + " (status " + response.status() + ")";
                }
            }
            // Only a passing request feeds the ones that follow it.
            capture(saved, response);
            return null;
        } catch (IOException | IllegalArgumentException e) {
            return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrupted";
        }
    }

    /** Stores captured values in the active environment. */
    private void capture(SavedRequest saved, HttpRequestHandler.Response response) {
        for (Capture capture : collections.captures(saved.id())) {
            String value = capture.extract(response.headers(), response.body());
            collections.setVariable(collections.activeEnvironment(), capture.variable(), value);
            ui.info("Captured {{" + capture.variable() + "}}");
        }
    }

    private void capture(String argument) {
        String[] parts = argument.split("\\s+", 4);
        if (parts.length == 2 && parts[1].equals("clear")) {
            collections.clearCaptures(requireRequest(parts[0]).id());
            ui.success("Captures cleared");
        } else if (parts.length == 4) {
            SavedRequest saved = requireRequest(parts[0]);
            collections.addCapture(saved.id(),
                    new Capture(parts[1], parts[2], Tokenizer.unquote(parts[3])));
            ui.success("Capture added to " + saved.name());
        } else {
            ui.error("Usage: api capture <id> <variable> body <json.path> | header <name> | clear");
        }
    }

    private void expect(String argument) {
        String[] parts = argument.split("\\s+", 3);
        if (parts.length == 2 && parts[1].equals("clear")) {
            collections.clearAssertions(requireRequest(parts[0]).id());
            ui.success("Expectations cleared");
        } else if (parts.length == 3) {
            SavedRequest saved = requireRequest(parts[0]);
            collections.addAssertion(saved.id(), new Assertion(parts[1], Tokenizer.unquote(parts[2])));
            ui.success("Expectation added to " + saved.name());
        } else {
            ui.error("Usage: api expect <id> status <code> | contains <text> | clear");
        }
    }

    /** Prompts for each field; an empty answer keeps the current value. */
    private void editApi(String argument) {
        SavedRequest saved = requireRequest(argument);
        ApiRequest request = saved.request();
        String name = keep("Name", saved.name());
        String method = keep("HTTP method", request.method()).toUpperCase();
        if (!method.matches("[A-Z]+")) {
            ui.error("Invalid HTTP method: " + method);
            return;
        }
        String url = keep("URL", request.url());
        checkUrl(url);
        Map<String, String> headers = request.headers();
        if (console.confirm("Replace the " + headers.size() + " header(s)?")) {
            headers = askHeaders();
        }
        String body = request.body();
        if (console.confirm("Change the body?")) {
            body = askBody(body);
        }
        String description = keep("Description", saved.description() == null ? "" : saved.description());
        collections.updateRequest(saved.id(), name, new ApiRequest(method, url, headers, body), description);
        ui.success("API request updated: " + name);
    }

    // A URL with placeholders can only be checked once the variables are known.
    private static void checkUrl(String url) {
        if (!url.contains("{{")) {
            HttpRequestHandler.toUri(url);
        }
    }

    private String keep(String label, String current) {
        String answer = console.ask(label + " [" + current + "]:");
        return answer.isEmpty() ? current : answer;
    }

    void exportGroup(String argument) {
        List<String> words = Tokenizer.split(argument);
        if (words.size() != 2) {
            ui.error("Usage: export <group> <file>");
            return;
        }
        Group group = requireGroup(words.get(0));
        List<PostmanFormat.Entry> entries = collections.requestsIn(group.id()).stream()
                .map(s -> new PostmanFormat.Entry(s.name(), s.request(), s.description(),
                        collections.assertions(s.id()), collections.captures(s.id())))
                .toList();
        Path file = Path.of(words.get(1));
        try {
            Files.writeString(file, PostmanFormat.write(group.name(), entries), StandardOpenOption.CREATE_NEW);
            Console.restrictToOwner(file);
        } catch (FileAlreadyExistsException e) {
            ui.error("File already exists: " + file);
            return;
        } catch (IOException e) {
            ui.error("Cannot write " + file + ": " + e.getMessage());
            return;
        }
        ui.success("Exported " + entries.size() + " request(s) to " + file);
        if (entries.stream().flatMap(e -> e.request().headers().keySet().stream()).anyMatch(Secrets::isSecret)) {
            ui.warning("The file contains credentials in plain text");
        }
    }

    void importCollection(String argument) {
        List<String> words = Tokenizer.split(argument);
        if (words.isEmpty() || words.size() > 2) {
            ui.error("Usage: import <file> [group]");
            return;
        }
        PostmanFormat.Collection collection;
        try {
            collection = PostmanFormat.read(Files.readString(Path.of(words.get(0))));
        } catch (IOException e) {
            ui.error("Cannot read " + words.get(0) + ": " + e.getMessage());
            return;
        }
        Group group = collections.importGroup(
                words.size() == 2 ? words.get(1) : collection.name(), collection.entries());
        collection.warnings().forEach(ui::warning);
        ui.success("Imported " + collection.entries().size() + " request(s) into " + group.name());
    }

    /** {@code env [list | use <name>]} */
    void environment(String argument) {
        List<String> words = Tokenizer.split(argument);
        if (words.isEmpty() || words.equals(List.of("list"))) {
            String active = collections.activeEnvironment();
            for (String name : collections.environments()) {
                System.out.println((name.equals(active) ? "* " : "  ") + name);
            }
        } else if (words.size() == 2 && words.get(0).equals("use") && words.get(1).matches(Variables.NAME)) {
            collections.useEnvironment(words.get(1));
            ui.success("Environment: " + words.get(1));
        } else {
            ui.error("Usage: env [list | use <name>]");
        }
    }

    /** {@code var [list | set <name> <value> | unset <name>]} */
    void variable(String argument) {
        String[] parts = argument.split("\\s+", 3);
        String environment = collections.activeEnvironment();
        switch (parts[0]) {
            case "", "list" -> collections.variables(environment).forEach((name, value) ->
                    System.out.println("  " + name + " = " + (Secrets.isSecret(name) ? "********" : value)));
            case "set" -> {
                if (parts.length < 3 || !parts[1].matches(Variables.NAME)) {
                    ui.error("Usage: var set <name> <value>");
                    return;
                }
                collections.setVariable(environment, parts[1], Tokenizer.unquote(parts[2]));
                ui.success("Set " + parts[1] + " in " + environment);
            }
            case "unset" -> {
                if (parts.length == 2 && collections.unsetVariable(environment, parts[1])) {
                    ui.success("Removed " + parts[1]);
                } else {
                    ui.error("No such variable in " + environment);
                }
            }
            default -> ui.error("Usage: var [list | set <name> <value> | unset <name>]");
        }
    }

    private void createGroup(String argument) {
        List<String> words = Tokenizer.split(argument);
        if (words.isEmpty()) {
            ui.error("Usage: group create <name> [description]");
            return;
        }
        String description = String.join(" ", words.subList(1, words.size()));
        if (description.isEmpty() && console.isInteractive()) {
            description = console.ask("Enter group description (optional):");
        }
        Group group = collections.createGroup(words.get(0), description);
        ui.success("Group created: " + group.name() + " (ID " + group.id() + ")");
    }

    private void listGroups() {
        List<Group> groups = collections.allGroups();
        if (groups.isEmpty()) {
            ui.info("No API groups found. Create one using 'group create <name>'");
        }
        for (Group group : groups) {
            String description = group.description();
            System.out.println("  " + group.id() + ". " + group.name()
                    + (description == null || description.isEmpty() ? "" : " - " + description));
        }
    }

    private Group requireGroup(String idOrName) {
        return collections.findGroup(idOrName)
                .orElseThrow(() -> new IllegalArgumentException("Group not found: " + idOrName));
    }

    private void showGroup(String idOrName) {
        Group group = requireGroup(idOrName);
        ui.info("Group " + group.id() + ": " + group.name());
        List<SavedRequest> requests = collections.requestsIn(group.id());
        if (requests.isEmpty()) {
            ui.info("No API requests in this group");
        }
        for (SavedRequest saved : requests) {
            System.out.println("  " + saved.id() + ". [" + saved.request().method() + "] "
                    + saved.name() + " - " + saved.request().url());
        }
    }

    private void renameGroup(String argument) {
        String[] parts = argument.split("\\s+", 2);
        if (parts.length < 2) {
            ui.error("Usage: group rename <id> <new_name>");
            return;
        }
        Group group = requireGroup(parts[0]);
        String name = Tokenizer.unquote(parts[1]);
        collections.renameGroup(group.id(), name);
        ui.success("Group renamed to: " + name);
    }

    private void deleteGroup(String argument) {
        Group group = requireGroup(Tokenizer.unquote(argument));
        if (!console.confirm("Delete group '" + group.name() + "' and all its requests?")) {
            ui.info("Deletion cancelled");
            return;
        }
        collections.deleteGroup(group.id());
        ui.success("Group deleted");
    }

    private void saveApi(String argument) {
        List<String> words = Tokenizer.split(argument);
        if (words.size() < 2) {
            ui.error("Usage: api save <group_id|group_name> <name>");
            return;
        }
        Group group = requireGroup(words.get(0));
        String name = String.join(" ", words.subList(1, words.size()));

        String method = console.ask("HTTP method (GET, POST, PUT, PATCH, DELETE):").toUpperCase();
        if (!method.matches("GET|POST|PUT|PATCH|DELETE")) {
            ui.error("Invalid HTTP method: " + method);
            return;
        }
        String url = console.ask("URL:");
        checkUrl(url); // before asking for more
        Map<String, String> headers = askHeaders();
        String body = method.matches("POST|PUT|PATCH") ? askBody(null) : null;
        String description = console.ask("Description (optional):");
        collections.saveRequest(group.id(), name, new ApiRequest(method, url, headers, body), description);
        ui.success("API request saved: " + name);
    }

    Map<String, String> askHeaders() {
        Map<String, String> headers = new LinkedHashMap<>();
        while (console.confirm("Add header?")) {
            String name = console.ask("Header name:");
            String value = console.ask("Header value:");
            if (!name.isEmpty()) {
                headers.put(name, value);
            }
        }
        return headers;
    }

    /** The editor, when chosen, starts with the current body if there is one. */
    String askBody(String current) {
        String body = console.ask("Request body (type it, or 'json' / 'edit' to open the editor):");
        if (body.equalsIgnoreCase("json")) {
            return editor.editJson(current == null ? "{}" : current);
        }
        if (body.equalsIgnoreCase("edit")) {
            return editor.editText(current == null ? "" : current);
        }
        return body;
    }

    /** Offers to store a request that has just been executed. */
    void offerToSave(ApiRequest request) {
        if (!console.isInteractive() || !console.confirm("Save this request?")) {
            return;
        }
        String name = console.ask("Name for this request:");
        if (name.isEmpty()) {
            ui.error("Request name cannot be empty");
            return;
        }
        List<Group> groups = collections.allGroups();
        for (int i = 0; i < groups.size(); i++) {
            System.out.println("  " + (i + 1) + ". " + groups.get(i).name());
        }
        int create = groups.size() + 1;
        System.out.println("  " + create + ". Create new group");
        int choice;
        try {
            choice = Integer.parseInt(console.ask("Enter your choice (1-" + create + "):"));
        } catch (NumberFormatException e) {
            choice = 0;
        }
        if (choice < 1 || choice > create) {
            ui.error("Invalid choice; request not saved");
            return;
        }
        Group group = choice < create
                ? groups.get(choice - 1)
                : collections.createGroup(console.ask("New group name:"),
                        console.ask("Group description (optional):"));
        collections.saveRequest(group.id(), name, request, console.ask("Description (optional):"));
        ui.success("API request saved: " + name);
    }

    private static int parseId(String argument) {
        try {
            return Integer.parseInt(argument.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("A numeric request ID is required");
        }
    }

    private SavedRequest requireRequest(String argument) {
        int id = parseId(argument);
        return collections.findRequest(id)
                .orElseThrow(() -> new IllegalArgumentException("API request not found: " + id));
    }

    private void showApi(String argument) {
        SavedRequest saved = requireRequest(argument);
        ApiRequest request = saved.request();
        System.out.println("  ID: " + saved.id());
        System.out.println("  Name: " + saved.name());
        System.out.println("  Method: " + request.method());
        System.out.println("  URL: " + request.url());
        if (saved.description() != null && !saved.description().isEmpty()) {
            System.out.println("  Description: " + saved.description());
        }
        request.headers().forEach((name, value) -> System.out.println("  Header: " + name + ": "
                + (Secrets.isSecret(name) && !value.contains("{{") ? "********" : value)));
        collections.assertions(saved.id()).forEach(a -> System.out.println("  Expect: " + a));
        collections.captures(saved.id()).forEach(c -> System.out.println("  Capture: " + c));
        if (request.body() != null) {
            JsonFormatter json = new JsonFormatter();
            System.out.println("  Body:");
            System.out.println(json.isValidJson(request.body())
                    ? json.formatJson(request.body())
                    : request.body());
        }
    }

    private void deleteApi(String argument) {
        SavedRequest saved = requireRequest(argument);
        if (!console.confirm("Delete request '" + saved.name() + "'?")) {
            ui.info("Deletion cancelled");
            return;
        }
        collections.deleteRequest(saved.id());
        ui.success("API request deleted");
    }
}
