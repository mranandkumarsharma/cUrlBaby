package com.curlbaby;

/** A check on a response: {@code status} equals a code, or the body {@code contains} text. */
record Assertion(String kind, String expected) {

    Assertion {
        if (!(kind.equals("status") && expected.matches("[1-5]\\d\\d")
                || kind.equals("contains") && !expected.isEmpty())) {
            throw new IllegalArgumentException("Expectation must be 'status <code>' or 'contains <text>'");
        }
    }

    boolean passes(int status, String body) {
        return kind.equals("status") ? status == Integer.parseInt(expected) : body.contains(expected);
    }

    @Override
    public String toString() {
        return kind + " " + expected;
    }
}
