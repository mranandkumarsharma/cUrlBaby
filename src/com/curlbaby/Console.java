package com.curlbaby;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.jline.builtins.Nano;
import org.jline.keymap.KeyMap;
import org.jline.reader.Binding;
import org.jline.reader.Candidate;
import org.jline.reader.Completer;
import org.jline.reader.EndOfFileException;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.reader.ParsedLine;
import org.jline.reader.Reference;
import org.jline.reader.UserInterruptException;
import org.jline.reader.impl.DefaultParser;
import org.jline.terminal.TerminalBuilder;

/**
 * The single owner of standard input. Uses JLine (line editing, arrow-key
 * history) on a terminal and a plain reader when input is piped.
 */
class Console {

    /** Thrown when the user presses Ctrl-C / Ctrl-D while answering a prompt. */
    static class Cancelled extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Cancelled() {
            super("Cancelled");
        }
    }

    private static final int MAX_HISTORY = 100;
    private static final Pattern CREDENTIALS = Pattern.compile(
            "(?i)^var\\s+set\\s+\\S*(token|secret|password|passwd|key|auth|cookie)"
                    + "|(authorization|cookie|api-key|token)\\s*:"
                    + "|^curl\\b.*\\s(-u|--user|-b|--cookie)");

    private final LineReader terminal;
    private final BufferedReader plain;
    private final boolean interactive;
    private final List<String> history = new ArrayList<>();
    private final Path historyFile;
    private boolean promptsToStderr;
    private Consumer<Path> editor;
    private final CommandCompleter completer;

    /** Delegates to the real completer, and only while a command is being typed. */
    private static final class CommandCompleter implements Completer {
        private Completer delegate;
        private boolean active;

        @Override
        public void complete(LineReader reader, ParsedLine line, List<Candidate> candidates) {
            if (active && delegate != null) {
                delegate.complete(reader, line, candidates);
            }
        }
    }

    private Console(LineReader terminal, BufferedReader plain, boolean interactive, Path historyFile) {
        this(terminal, plain, interactive, historyFile, new CommandCompleter());
    }

    private Console(LineReader terminal, BufferedReader plain, boolean interactive, Path historyFile,
            CommandCompleter completer) {
        this.completer = completer;
        this.terminal = terminal;
        this.plain = plain;
        this.interactive = interactive;
        this.historyFile = historyFile;
        loadHistory();
    }

    static Console system(Path historyFile) {
        try {
            DefaultParser parser = new DefaultParser();
            parser.setEscapeChars(null); // keep backslashes in JSON and URLs
            CommandCompleter completer = new CommandCompleter();
            LineReader reader = LineReaderBuilder.builder()
                    .completer(completer)
                    .terminal(TerminalBuilder.builder().system(true).dumb(false).build())
                    .parser(parser)
                    .option(LineReader.Option.DISABLE_EVENT_EXPANSION, true)
                    .build();
            // Some terminals send the ANSI arrow codes even in keypad mode.
            KeyMap<Binding> keys = reader.getKeyMaps().get(LineReader.MAIN);
            keys.bind(new Reference(LineReader.UP_LINE_OR_HISTORY), "\033[A");
            keys.bind(new Reference(LineReader.DOWN_LINE_OR_HISTORY), "\033[B");
            return new Console(reader, null, true, historyFile, completer);
        } catch (IOException | IllegalStateException e) {
            // Not a terminal (piped or redirected input).
            BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            return new Console(null, in, false, historyFile);
        }
    }

    /** For tests and scripting. */
    static Console of(BufferedReader in, boolean interactive) {
        return new Console(null, in, interactive, null);
    }

    /** For one-shot use: answers come from stdin, questions go to stderr. */
    static Console scripted(BufferedReader in) {
        Console console = new Console(null, in, false, null);
        console.promptsToStderr = true;
        return console;
    }

    /** For tests of history persistence. */
    static Console of(BufferedReader in, boolean interactive, Path historyFile) {
        return new Console(null, in, interactive, historyFile);
    }

    void setCompleter(Completer delegate) {
        completer.delegate = delegate;
    }

    /** For tests: stands in for the full-screen editor. */
    void setEditor(Consumer<Path> editor) {
        this.editor = editor;
    }

    /** Opens the built-in editor on a file. Returns false without a terminal. */
    boolean edit(Path file) throws IOException {
        if (editor != null) {
            editor.accept(file);
            return true;
        }
        if (terminal == null) {
            return false;
        }
        Path absolute = file.toAbsolutePath();
        Nano nano = new Nano(terminal.getTerminal(), absolute.getParent());
        nano.open(absolute.getFileName().toString());
        nano.run();
        return true;
    }

    boolean isInteractive() {
        return interactive;
    }

    /** Reads a command and records it in history. Returns null at end of input. */
    String readCommand(String prompt) {
        String line;
        try {
            line = read(prompt, true);
        } catch (UserInterruptException e) {
            return "";
        } catch (EndOfFileException e) {
            return null;
        }
        if (line == null) {
            return null;
        }
        line = line.trim();
        if (!line.isEmpty() && (history.isEmpty() || !history.get(history.size() - 1).equals(line))) {
            history.add(line);
            if (history.size() > MAX_HISTORY) {
                history.remove(0);
            }
        }
        return line;
    }

    /** Asks a question. Answers are never recorded in history. */
    String ask(String prompt) {
        try {
            String line = read(prompt + " ", false);
            if (line == null) {
                throw new Cancelled();
            }
            return line.trim();
        } catch (UserInterruptException | EndOfFileException e) {
            throw new Cancelled();
        }
    }

    boolean confirm(String question) {
        String answer = ask(question + " (y/n):");
        return answer.equalsIgnoreCase("y") || answer.equalsIgnoreCase("yes");
    }

    private String read(String prompt, boolean record) {
        if (terminal != null) {
            completer.active = record;
            terminal.setVariable(LineReader.DISABLE_HISTORY, !record);
            return terminal.readLine(prompt);
        }
        if (promptsToStderr) {
            System.err.print(prompt);
            System.err.flush();
        } else if (interactive) {
            System.out.print(prompt);
            System.out.flush();
        }
        try {
            return plain.readLine();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    List<String> history() {
        return List.copyOf(history);
    }

    void clearHistory() {
        history.clear();
        if (terminal != null) {
            try {
                terminal.getHistory().purge();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    private void loadHistory() {
        if (historyFile == null || !Files.exists(historyFile)) {
            return;
        }
        try {
            List<String> lines = Files.readAllLines(historyFile, StandardCharsets.UTF_8);
            for (String line : lines.subList(Math.max(0, lines.size() - MAX_HISTORY), lines.size())) {
                if (!line.isBlank()) {
                    history.add(line);
                    if (terminal != null) {
                        terminal.getHistory().add(line);
                    }
                }
            }
        } catch (IOException e) {
            System.err.println("Could not load command history: " + e.getMessage());
        }
    }

    /** Commands may contain tokens, so the file is readable by its owner only. */
    void saveHistory() {
        if (historyFile == null) {
            return;
        }
        try {
            if (!Files.exists(historyFile)) {
                Files.createFile(historyFile);
            }
            restrictToOwner(historyFile);
            // Lines that carry credentials stay in memory only.
            Files.write(historyFile, history.stream().filter(l -> !CREDENTIALS.matcher(l).find()).toList(),
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("Could not save command history: " + e.getMessage());
        }
    }

    static void restrictToOwner(Path file) throws IOException {
        if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        }
    }
}
