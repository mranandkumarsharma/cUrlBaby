package com.curlbaby;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

public final class CurlBabyApp {

    private CurlBabyApp() {
    }

    public static void main(String[] args) {
        Path home = Path.of(System.getProperty("user.home"));
        if (args.length > 0) {
            System.exit(runOnce(home, args));
        }
        Console console = Console.system(home.resolve(".curlbaby_history"));
        UIManager ui = new UIManager(console.isInteractive());
        Runtime.getRuntime().addShutdownHook(new Thread(console::saveHistory));

        if (console.isInteractive()) {
            ui.printWelcomeScreen();
        }
        try (ApiCollectionManager collections = new ApiCollectionManager(home.resolve("curlbaby.db"))) {
            console.setCompleter(new Completion(collections));
            run(console, ui, new CommandProcessor(console, ui, collections));
        }
    }

    /** One command from the command line. Returns the exit code. */
    private static int runOnce(Path home, String[] args) {
        Console console = Console.scripted(
                new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)));
        UIManager ui = new UIManager(false, true);
        try (ApiCollectionManager collections = new ApiCollectionManager(home.resolve("curlbaby.db"))) {
            new CommandProcessor(console, ui, collections).processArguments(List.of(args));
        }
        return ui.failed() ? 1 : 0;
    }

    static void run(Console console, UIManager ui, CommandProcessor processor) {
        String line;
        while ((line = console.readCommand(ui.prompt())) != null) {
            if (!processor.process(line)) {
                break;
            }
        }
        ui.printExitMessage();
    }
}
