package com.advancedbank.model;

import java.util.UUID;

/** A bank account. Fields are only mutated by BankService while it holds its lock. */
public final class Account {

    private final UUID uuid;
    private final String number;
    private final long createdAt;
    private volatile String username;
    private volatile long balance;
    private volatile long totalDeposited;
    private volatile long totalWithdrawn;

    public Account(UUID uuid, String username, String number, long balance, long createdAt) {
        this.uuid = uuid;
        this.username = username;
        this.number = number;
        this.balance = balance;
        this.createdAt = createdAt;
    }

    public UUID getUuid() { return uuid; }
    public String getNumber() { return number; }
    public long getCreatedAt() { return createdAt; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public long getBalance() { return balance; }
    public void setBalance(long balance) { this.balance = balance; }
    public long getTotalDeposited() { return totalDeposited; }
    public void setTotalDeposited(long v) { this.totalDeposited = v; }
    public long getTotalWithdrawn() { return totalWithdrawn; }
    public void setTotalWithdrawn(long v) { this.totalWithdrawn = v; }
}