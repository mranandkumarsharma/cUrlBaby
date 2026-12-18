package com.curlbaby;

import com.curlbaby.ApiCollectionManager.Group;
import com.curlbaby.ApiCollectionManager.SavedRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The {@code group}, {@code api} and {@code run} commands. */
class ApiCollectionCommands {

    private final ApiCollectionManager collections;
    private final Console console;
    private final UIManager ui;
    private final HttpRequestHandler http;
    private final SimpleJsonEditor editor;

    private final Variables variables;

    ApiCollectionCommands(ApiCollectionManager collections, Console console, UIManager ui,
            HttpRequestHandler http, Variables variables) {
        this.variables = variables;
        this.collections = collections;
        this.console = console;
        this.ui = ui;
        this.http = http;
        this.editor = new SimpleJsonEditor(console, ui);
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
            case "delete" -> deleteApi(rest);
            default -> ui.error("Usage: api <save|list|show|delete>");
        }
    }

    void run(String argument) {
        SavedRequest saved = requireRequest(argument);
        ui.info("Running saved request: " + saved.name());
        http.execute(saved.request(), true);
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
                    System.out.println("  " + name + " = " + (isSecret(name) ? "********" : value)));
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

    private static boolean isSecret(String name) {
        return name.toLowerCase().matches(".*(token|secret|password|passwd|key|auth).*");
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
        HttpRequestHandler.toUri(variables.apply(url)); // validate before asking for more
        Map<String, String> headers = askHeaders();
        String body = method.matches("POST|PUT|PATCH") ? askBody() : null;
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

    String askBody() {
        String body = console.ask("Request body (enter 'json' for the JSON editor, or type it):");
        return body.equalsIgnoreCase("json") ? editor.editJson("{}") : body;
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
        request.headers().forEach((name, value) -> System.out.println("  Header: " + name + ": " + value));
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
