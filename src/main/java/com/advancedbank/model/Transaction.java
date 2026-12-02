package com.advancedbank.model;

import com.advancedbank.util.Money;

import java.util.LinkedHashMap;
import java.util.Map;

/** One history entry. Amounts are in cents. */
public record Transaction(String id, TransactionType type, long amount, long timestamp,
                          String sender, String recipient, long balanceAfter) {

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("type", type.name());
        m.put("amount", Money.toDouble(amount));
        m.put("time", timestamp);
        m.put("sender", sender);
        m.put("recipient", recipient);
        m.put("balance-after", Money.toDouble(balanceAfter));
        return m;
    }

    /** Returns null if the map is malformed. */
    public static Transaction fromMap(Map<?, ?> m) {
        try {
            TransactionType type = TransactionType.valueOf(String.valueOf(m.get("type")));
            long amount = Money.fromDouble(((Number) m.get("amount")).doubleValue());
            long time = ((Number) m.get("time")).longValue();
            Object bal = m.get("balance-after");
            long after = bal instanceof Number n ? Money.fromDouble(n.doubleValue()) : 0L;
            return new Transaction(String.valueOf(m.get("id")), type, amount, time,
                    String.valueOf(m.get("sender")), String.valueOf(m.get("recipient")), after);
        } catch (RuntimeException ex) {
            return null;
        }
    }
}