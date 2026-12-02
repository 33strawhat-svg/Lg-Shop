package com.advancedbank.bank;

/** Outcome of an operation: a messages.yml key plus its placeholder pairs. */
public record Result(boolean success, String key, String[] kv) {

    public static Result ok(String key, String... kv) {
        return new Result(true, key, kv);
    }

    public static Result fail(String key, String... kv) {
        return new Result(false, key, kv);
    }
}