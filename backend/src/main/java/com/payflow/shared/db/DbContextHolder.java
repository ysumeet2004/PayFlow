package com.payflow.shared.db;

import java.util.function.Supplier;

public final class DbContextHolder {

    private static final ThreadLocal<DbContext> CURRENT = new ThreadLocal<>();

    private DbContextHolder() {
    }

    public static DbContext get() {
        DbContext context = CURRENT.get();
        return context == null ? DbContext.EMPTY : context;
    }

    public static void set(DbContext context) {
        CURRENT.set(context);
    }

    public static void clear() {
        CURRENT.remove();
    }

    public static <T> T callWith(DbContext context, Supplier<T> action) {
        DbContext previous = CURRENT.get();
        CURRENT.set(context);
        try {
            return action.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    public static void runWith(DbContext context, Runnable action) {
        callWith(context, () -> {
            action.run();
            return null;
        });
    }
}
