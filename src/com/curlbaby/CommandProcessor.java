package com.curlbaby;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

class CommandProcessor {

    private static final String HELP = """

            HTTP
              get|delete <url>          Send a request
              post|put|patch <url>      Send a request with a body (interactive)
              curl [options] <url>      -X -H -d --data-raw --data-binary --data-urlencode
                                        --json -u -A -e -b -G -I -L -o
            JSON
              json format|compact|validate|edit <json>
            Editor (^O saves, ^X leaves)
              edit <file>               Edit a file, e.g. a body for curl -d @file
              json edit [json]
            Saved requests
              group create <name> [description] | list | show <id|name>
              group rename <id> <new_name> | delete <id|name>
              api save <group> <name> | list <group> | show <id> | delete <id>
              api edit <id>
              api expect <id> status <code> | contains <text> | clear
              api capture <id> <variable> body <json.path> | header <name>
              api capture <id> clear
              run <id> [-o <file>]
              test <group>                    Run a group and check expectations
              export <group> <file> | import <file> [group]    (Postman v2.1)
            Variables (use as {{name}} in URLs, headers and bodies)
              env [list | use <name>]
              var [list | set <name> <value> | unset <name>]
            Settings
              set timeout <seconds>
              set headers <Name:value,...>     ('set headers none' clears them)
            Other
              history [clear], status, clear, help, exit
            """;

    private final Console console;
    private final UIManager ui;
    private final ApiCollectionManager collections;
    private final HttpRequestHandler http;
    private final ApiCollectionCommands saved;
    private final JsonFormatter json = new JsonFormatter();
    private final TextEditor editor;

    private final Variables variables;

    CommandProcessor(Console console, UIManager ui, ApiCollectionManager collections) {
        this.console = console;
        this.ui = ui;
        this.collections = collections;
        this.variables = new Variables(collections);
        this.http = new HttpRequestHandler(ui, variables);
        this.saved = new ApiCollectionCommands(collections, console, ui, http, variables);
        this.editor = new TextEditor(console, ui);
    }

    /** Runs one command. Returns false when the application should exit. */
    boolean process(String input) {
        String[] parts = input.trim().split("\\s+", 2);
        String command = parts[0].toLowerCase();
        String argument = parts.length > 1 ? parts[1].trim() : "";
        boolean[] exit = new boolean[1];
        guard(() -> {
            switch (command) {
                case "" -> {
                }
                case "exit", "quit" -> {
                    exit[0] = true;
                }
                case "help", "?" -> System.out.println(HELP);
                case "clear", "cls" -> {
                    System.out.print("\033[2J\033[H");
                    System.out.flush();
                }
                case "history" -> history(argument);
                case "status" -> status();
                case "get", "delete" -> send(command, argument, false);
                case "post", "put", "patch" -> send(command, argument, true);
                case "curl" -> curl(Tokenizer.split(argument));
                case "json" -> json(argument);
                case "edit" -> editFile(Tokenizer.unquote(argument));
                case "group" -> saved.group(argument);
                case "api" -> saved.api(argument);
                case "run" -> saved.run(argument);
                case "test" -> saved.test(argument);
                case "export" -> saved.exportGroup(argument);
                case "import" -> saved.importCollection(argument);
                case "env" -> saved.environment(argument);
                case "var" -> saved.variable(argument);
                case "set" -> set(argument);
                case "collection" -> ui.info("'collection' was replaced by 'group' and 'api'. Type 'help'.");
                default -> ui.error("Unknown command: " + command + " (type 'help')");
            }
        });
        return !exit[0];
    }

    /** Runs one command given as operating-system arguments. */
    void processArguments(List<String> args) {
        String command = args.get(0).toLowerCase();
        List<String> rest = args.subList(1, args.size());
        if (command.equals("curl")) {
            // The shell has already split and unquoted the words.
            guard(() -> curl(rest));
            return;
        }
        boolean words = List.of("group", "api", "export", "import", "test").contains(command);
        process(command + " " + rest.stream()
                .map(word -> words ? Tokenizer.quote(word) : word)
                .collect(Collectors.joining(" ")));
    }

    private void guard(Runnable action) {
        try {
            action.run();
        } catch (Console.Cancelled e) {
            ui.error("Cancelled");
        } catch (IllegalArgumentException | ApiCollectionManager.StorageException e) {
            ui.error(e.getMessage());
        } catch (RuntimeException e) {
            // A bug in one command must not end the session.
            ui.error("Unexpected error: " + e);
        }
    }

    private void send(String method, String url, boolean withBody) {
        if (url.isEmpty()) {
            ui.error("Usage: " + method + " <url>");
            return;
        }
        HttpRequestHandler.toUri(variables.apply(url)); // fail before prompting
        Map<String, String> headers = new LinkedHashMap<>();
        String body = null;
        if (withBody) {
            String type = console.ask("Content-Type (default: application/json):");
            headers.put("Content-Type", type.isEmpty() ? "application/json" : type);
            body = saved.askBody(null);
            headers.putAll(saved.askHeaders());
        }
        ApiRequest request = new ApiRequest(method.toUpperCase(), url, headers, body);
        if (http.execute(request, true) != null) {
            saved.offerToSave(request);
        }
    }

    private void curl(List<String> args) {
        CurlParser.Command command = CurlParser.parse(args, variables::apply);
        Path output = command.output() == null ? null : Path.of(command.output());
        HttpRequestHandler.Response response =
                http.execute(command.request(), command.followRedirects(), output);
        if (response != null && output == null && console.isInteractive() && json.isValidJson(response.body())
                && console.confirm("Edit this JSON?")) {
            System.out.println(editor.editJson(json.formatJson(response.body())));
        }
    }

    private void editFile(String name) {
        if (name.isEmpty()) {
            ui.error("Usage: edit <file>");
            return;
        }
        Path file = Path.of(name);
        if (Files.isDirectory(file)) {
            ui.error("Not a file: " + name);
        } else {
            editor.open(file);
        }
    }

    private void json(String argument) {
        if (argument.equalsIgnoreCase("edit")) {
            System.out.println(editor.editJson("{}"));
            return;
        }
        String[] parts = argument.split("\\s+", 2);
        if (parts.length < 2) {
            ui.error("Usage: json <format|compact|validate|edit> <json>");
            return;
        }
        String text = Tokenizer.unquote(parts[1]);
        switch (parts[0].toLowerCase()) {
            case "format" -> System.out.println(json.formatJson(text));
            case "compact" -> System.out.println(json.compactJson(text));
            case "edit" -> System.out.println(editor.editJson(text));
            case "validate" -> {
                json.compactJson(text); // throws with the reason if invalid
                ui.success("Valid JSON");
            }
            default -> ui.error("Unknown JSON action: " + parts[0]);
        }
    }

    private void set(String argument) {
        String[] parts = argument.split("\\s+", 2);
        if (parts.length < 2) {
            ui.error("Usage: set <timeout|headers> <value>");
            return;
        }
        switch (parts[0].toLowerCase()) {
            case "timeout" -> {
                if (!parts[1].matches("\\d{1,6}")) {
                    ui.error("Timeout must be a positive number of seconds");
                    return;
                }
                http.setTimeout(Integer.parseInt(parts[1]));
                ui.success("Timeout set to " + parts[1] + " seconds");
            }
            case "headers" -> {
                http.setDefaultHeaders(Tokenizer.unquote(parts[1]));
                ui.success("Default headers updated");
            }
            default -> ui.error("Unknown setting: " + parts[0]);
        }
    }

    private void history(String argument) {
        if (argument.equals("clear")) {
            console.clearHistory();
            ui.success("Command history cleared");
            return;
        }
        List<String> history = console.history();
        for (int i = 0; i < history.size(); i++) {
            System.out.printf("  %3d  %s%n", i + 1, history.get(i));
        }
    }

    private void status() {
        System.out.println("Commands in history: " + console.history().size());
        System.out.println("API groups: " + collections.allGroups().size());
    }
}
