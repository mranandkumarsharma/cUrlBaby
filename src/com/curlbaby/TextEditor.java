package com.curlbaby;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Edits text in the built-in full-screen editor. Set CURLBABY_EDITOR to use
 * another program instead (for example "vim" or "code -w").
 */
class TextEditor {

    private final Console console;
    private final UIManager ui;
    private final JsonFormatter json = new JsonFormatter();

    TextEditor(Console console, UIManager ui) {
        this.console = console;
        this.ui = ui;
    }

    /** Returns the edited text, or the input unchanged if editing was not possible. */
    String editText(String text) {
        Path directory = null;
        Path file = null;
        try {
            // A private directory: the temporary file may hold credentials.
            directory = Files.createTempDirectory("curlbaby_");
            file = directory.resolve("body.txt");
            Files.writeString(file, text.isEmpty() ? text : text.stripTrailing() + "\n");
            if (!open(file)) {
                return text;
            }
            return Files.readString(file).stripTrailing();
        } catch (IOException e) {
            ui.error("Editing failed: " + e.getMessage());
            return text;
        } finally {
            delete(file);
            delete(directory);
        }
    }

    /** Like {@link #editText}, pretty-printed, and offers to fix invalid JSON. */
    String editJson(String text) {
        String current = json.isValidJson(text) ? json.formatJson(text) : text;
        while (true) {
            String edited = editText(current);
            if (edited.equals(current) || edited.isEmpty() || json.isValidJson(edited)) {
                return edited;
            }
            try {
                json.formatJson(edited);
            } catch (IllegalArgumentException e) {
                ui.warning(e.getMessage());
            }
            if (!console.confirm("Reopen the editor to fix it?")) {
                return edited;
            }
            current = edited;
        }
    }

    /** Edits a file in place. Returns false if no editor could be used. */
    boolean open(Path file) {
        if (!console.isInteractive()) {
            ui.error("The editor needs an interactive terminal");
            return false;
        }
        String external = System.getenv("CURLBABY_EDITOR");
        try {
            if (external == null || external.isBlank()) {
                if (console.edit(file)) {
                    return true;
                }
                ui.error("The editor needs an interactive terminal");
                return false;
            }
            List<String> command = Tokenizer.split(external);
            command.add(file.toString());
            if (new ProcessBuilder(command).inheritIO().start().waitFor() == 0) {
                return true;
            }
            ui.warning("Editor exited with an error; keeping the original text");
        } catch (IOException e) {
            ui.error("Cannot open the editor: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return false;
    }

    private static void delete(Path path) {
        if (path != null) {
            path.toFile().delete();
        }
    }
}
