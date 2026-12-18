package com.curlbaby;

import java.io.PrintStream;

/** Terminal output. Colours are off for pipes and when NO_COLOR is set. */
class UIManager {

    private final boolean color;
    private final boolean scripted;
    private boolean failed;

    UIManager(boolean terminal) {
        this(terminal, false);
    }

    /** When scripted, everything except response bodies goes to standard error. */
    UIManager(boolean terminal, boolean scripted) {
        this.color = terminal && !scripted && System.getenv("NO_COLOR") == null;
        this.scripted = scripted;
    }

    /** True once any error or HTTP status of 400 or above has been reported. */
    boolean failed() {
        return failed;
    }

    /** Stream for diagnostics, as opposed to the data a command was asked for. */
    PrintStream notes() {
        return scripted ? System.err : System.out;
    }

    private String paint(String code, String text) {
        return color ? "\033[" + code + "m" + text + "\033[0m" : text;
    }

    String prompt() {
        return paint("1;36", "> ");
    }

    void printWelcomeScreen() {
        System.out.println(paint("1;36", String.join("\n",
                "┌───────────────────────────────────────────────────┐",
                "│                 🍼  cUrlBaby  🍼                  │",
                "│         API Testing from the Command Line         │",
                "└───────────────────────────────────────────────────┘")));
        System.out.println(paint("1;35", String.join("\n",
                "                .---.",
                "               /     \\",
                "               \\.@-@./",
                "               /`\\_/`\\",
                "              //  _  \\\\",
                "             | \\     )|_",
                "            /`\\_`>  <_/ \\")));
        System.out.println(paint("1;33", "           The API Crawler Baby"));
        System.out.println(paint("1;32", "Type 'help' for available commands or 'exit' to quit"));
    }

    void printExitMessage() {
        System.out.println(paint("1;32", "✓ Thank you for using cUrlBaby. Goodbye!"));
    }

    void error(String message) {
        failed = true;
        notes().println(paint("1;31", "✗ " + message));
    }

    void warning(String message) {
        notes().println(paint("0;33", "⚠ " + message));
    }

    void info(String message) {
        notes().println(paint("0;36", "ℹ " + message));
    }

    void success(String message) {
        notes().println(paint("0;32", "✓ " + message));
    }

    void section(String title) {
        notes().println("\n" + paint("1;33", title));
    }

    void status(int status) {
        String code = status >= 400 ? "1;31" : status >= 300 ? "1;33" : "1;32";
        failed |= status >= 400;
        notes().println(paint(code, "📊 Status: " + status));
    }
}
