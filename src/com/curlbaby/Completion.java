package com.curlbaby;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jline.builtins.Completers;
import org.jline.reader.Candidate;
import org.jline.reader.Completer;
import org.jline.reader.LineReader;
import org.jline.reader.ParsedLine;

/** Tab completion for commands, group, environment and variable names, and files. */
class Completion implements Completer {

    private static final List<String> COMMANDS = List.of("api", "clear", "curl", "delete", "edit", "env",
            "exit", "export", "get", "group", "help", "history", "import", "json", "patch", "post", "put",
            "run", "set", "status", "test", "var");
    private static final Map<String, List<String>> SUBCOMMANDS = Map.of(
            "api", List.of("capture", "delete", "edit", "expect", "list", "save", "show"),
            "env", List.of("list", "use"),
            "group", List.of("create", "delete", "list", "rename", "show"),
            "history", List.of("clear"),
            "json", List.of("compact", "edit", "format", "validate"),
            "set", List.of("headers", "timeout"),
            "var", List.of("list", "set", "unset"));
    private static final Pattern OPEN_PLACEHOLDER = Pattern.compile("(.*)\\{\\{[A-Za-z0-9_.-]*");

    private final ApiCollectionManager store;
    private final Completer files = new Completers.FileNameCompleter();

    Completion(ApiCollectionManager store) {
        this.store = store;
    }

    @Override
    public void complete(LineReader reader, ParsedLine line, List<Candidate> candidates) {
        List<String> before = line.words().subList(0, line.wordIndex());
        if (wantsFile(before, line.word())) {
            files.complete(reader, line, candidates);
            return;
        }
        for (String value : options(before, line.word())) {
            // No space after a placeholder: the URL usually goes on.
            candidates.add(new Candidate(value, value, null, null, null, null, !value.endsWith("}}")));
        }
    }

    static boolean wantsFile(List<String> before, String word) {
        if (before.isEmpty() || word.contains("{{")) {
            return false;
        }
        String command = before.get(0).toLowerCase();
        return command.equals("edit") || command.equals("import")
                || command.equals("export") && before.size() == 2
                || before.get(before.size() - 1).equals("-o");
    }

    /** The possible words after {@code before}; JLine filters them by what was typed. */
    List<String> options(List<String> before, String word) {
        try {
            Matcher open = OPEN_PLACEHOLDER.matcher(word);
            if (open.matches()) {
                return store.variables(store.activeEnvironment()).keySet().stream()
                        .map(name -> open.group(1) + "{{" + name + "}}")
                        .toList();
            }
            if (before.isEmpty()) {
                return COMMANDS;
            }
            String command = before.get(0).toLowerCase();
            if (before.size() == 1) {
                if (command.equals("test") || command.equals("export")) {
                    return groupNames();
                }
                return SUBCOMMANDS.getOrDefault(command, List.of());
            }
            if (before.size() == 2) {
                String action = before.get(1).toLowerCase();
                if (command.equals("group") && List.of("show", "rename", "delete").contains(action)
                        || command.equals("api") && List.of("save", "list").contains(action)) {
                    return groupNames();
                }
                if (command.equals("env") && action.equals("use")) {
                    return store.environments();
                }
                if (command.equals("var") && List.of("set", "unset").contains(action)) {
                    return new ArrayList<>(store.variables(store.activeEnvironment()).keySet());
                }
            }
        } catch (ApiCollectionManager.StorageException e) {
            // Completion must never break the prompt; the command itself will report it.
        }
        return List.of();
    }

    private List<String> groupNames() {
        return store.allGroups().stream().map(group -> Tokenizer.quote(group.name())).toList();
    }
}
