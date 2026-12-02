package com.advancedbank.util;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.OptionalLong;

/** Money is stored as whole cents (long) to avoid floating point drift. */
public final class Money {

    /** Hard ceiling for any balance, in cents (one trillion). */
    public static final long MAX_BALANCE = 100_000_000_000_000L;

    private Money() {
    }

    public static OptionalLong parse(String raw) {
        return parse(raw, false);
    }

    /** Parses "250", "1,500.50", "2k", "1.5m", "3b" into cents. */
    public static OptionalLong parse(String raw, boolean allowZero) {
        if (raw == null) {
            return OptionalLong.empty();
        }
        String s = raw.trim().replace(",", "").replace("_", "").toLowerCase(Locale.ROOT);
        if (s.isEmpty() || s.length() > 30) {
            return OptionalLong.empty();
        }
        BigDecimal multiplier = BigDecimal.ONE;
        char last = s.charAt(s.length() - 1);
        boolean suffix = true;
        switch (last) {
            case 'k' -> multiplier = BigDecimal.valueOf(1_000L);
            case 'm' -> multiplier = BigDecimal.valueOf(1_000_000L);
            case 'b' -> multiplier = BigDecimal.valueOf(1_000_000_000L);
            default -> suffix = false;
        }
        if (suffix) {
            s = s.substring(0, s.length() - 1);
        }
        if (!s.matches("\\d{1,15}(\\.\\d{1,2})?")) {
            return OptionalLong.empty();
        }
        try {
            BigDecimal cents = new BigDecimal(s).multiply(multiplier).movePointRight(2);
            if (cents.compareTo(BigDecimal.valueOf(MAX_BALANCE)) > 0) {
                return OptionalLong.empty();
            }
            long value = cents.longValueExact();
            if (value < 0 || (value == 0 && !allowZero)) {
                return OptionalLong.empty();
            }
            return OptionalLong.of(value);
        } catch (ArithmeticException | NumberFormatException ex) {
            return OptionalLong.empty();
        }
    }

    /** Rounds a Vault/YAML double (dollars) to cents. */
    public static long fromDouble(double dollars) {
        if (Double.isNaN(dollars) || dollars <= 0) {
            return 0L;
        }
        return Math.min(Math.round(dollars * 100.0), MAX_BALANCE);
    }

    /** Floors a wallet balance to whole cents so we never try to move more than is owned. */
    public static long floorCents(double dollars) {
        if (Double.isNaN(dollars) || dollars <= 0) {
            return 0L;
        }
        return Math.min((long) Math.floor(dollars * 100.0 + 1e-6), MAX_BALANCE);
    }

    public static double toDouble(long cents) {
        return cents / 100.0;
    }
}