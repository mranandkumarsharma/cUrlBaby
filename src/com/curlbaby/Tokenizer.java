package com.curlbaby;

import java.util.ArrayList;
import java.util.List;

/** Splits a command line the way a POSIX shell quotes words. */
final class Tokenizer {

    private Tokenizer() {
    }

    static List<String> split(String line) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inToken = false;
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote == '\'') {
                if (c == quote) {
                    quote = 0;
                } else {
                    current.append(c);
                }
            } else if (c == '\\' && i + 1 < line.length()
                    && (quote == 0 || "\"\\".indexOf(line.charAt(i + 1)) >= 0)) {
                current.append(line.charAt(++i));
                inToken = true;
            } else if (quote == '"') {
                if (c == quote) {
                    quote = 0;
                } else {
                    current.append(c);
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
                inToken = true;
            } else if (Character.isWhitespace(c)) {
                if (inToken) {
                    tokens.add(current.toString());
                    current.setLength(0);
                    inToken = false;
                }
            } else {
                current.append(c);
                inToken = true;
            }
        }
        if (quote != 0) {
            throw new IllegalArgumentException("Unclosed quote");
        }
        if (inToken) {
            tokens.add(current.toString());
        }
        return tokens;
    }

    /** Quotes a word, if needed, so that {@link #split} returns it unchanged. */
    static String quote(String word) {
        if (!word.isEmpty() && word.chars().noneMatch(c -> Character.isWhitespace(c) || "\"'\\".indexOf(c) >= 0)) {
            return word;
        }
        return "\"" + word.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** Removes one pair of quotes surrounding the whole text, if present. */
    static String unquote(String text) {
        String s = text.trim();
        if (s.length() >= 2 && (s.charAt(0) == '"' || s.charAt(0) == '\'')
                && s.charAt(s.length() - 1) == s.charAt(0)) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }
}
