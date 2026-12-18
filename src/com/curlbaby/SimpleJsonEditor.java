package com.curlbaby;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Edits JSON in $VISUAL / $EDITOR (default: vi, or Notepad on Windows). */
class SimpleJsonEditor {

    private final Console console;
    private final UIManager ui;

    SimpleJsonEditor(Console console, UIManager ui) {
        this.console = console;
        this.ui = ui;
    }

    /** Returns the edited text, or the input unchanged if editing was not possible. */
    String editJson(String json) {
        if (!console.isInteractive()) {
            ui.error("The JSON editor needs an interactive terminal");
            return json;
        }
        String editor = System.getenv("VISUAL");
        if (editor == null || editor.isBlank()) {
            editor = System.getenv("EDITOR");
        }
        if (editor == null || editor.isBlank()) {
            editor = System.getProperty("os.name").startsWith("Windows") ? "notepad" : "vi";
        }
        Path file = null;
        try {
            file = Files.createTempFile("curlbaby_", ".json");
            Files.writeString(file, json);
            List<String> command = Tokenizer.split(editor);
            command.add(file.toString());
            if (new ProcessBuilder(command).inheritIO().start().waitFor() != 0) {
                ui.warning("Editor exited with an error; keeping the original JSON");
                return json;
            }
            String edited = Files.readString(file).trim();
            if (!new JsonFormatter().isValidJson(edited)) {
                ui.warning("The edited text is not valid JSON");
            }
            return edited;
        } catch (IOException e) {
            ui.error("Cannot launch editor '" + editor + "': " + e.getMessage());
            return json;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return json;
        } finally {
            if (file != null) {
                file.toFile().delete();
            }
        }
    }
}
