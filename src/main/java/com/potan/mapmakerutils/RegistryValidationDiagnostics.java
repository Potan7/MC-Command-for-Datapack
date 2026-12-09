package com.potan.mapmakerutils;

import net.minecraft.resources.ResourceKey;

import java.util.LinkedHashMap;
import java.util.Map;

public final class RegistryValidationDiagnostics implements AutoCloseable {
    private static final ThreadLocal<RegistryValidationDiagnostics> CURRENT = new ThreadLocal<>();
    private final RegistryValidationDiagnostics previous = CURRENT.get();
    private final Map<ResourceKey<?>, Exception> errors = new LinkedHashMap<>();

    public RegistryValidationDiagnostics() {
        CURRENT.set(this);
    }

    public static boolean active() {
        return CURRENT.get() != null;
    }

    public static boolean record(Map<ResourceKey<?>, Exception> errors) {
        var current = CURRENT.get();
        if (current == null) return false;
        current.errors.putAll(errors);
        return true;
    }

    public String message(String fallback) {
        return errors.entrySet().stream().limit(3).map(entry -> {
            Throwable cause = entry.getValue();
            while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
            return ReloadDiagnostics.registryFile(entry.getKey()) + " — " + cause.getMessage();
        }).reduce((left, right) -> left + "\n" + right).orElse(fallback);
    }

    @Override
    public void close() {
        if (previous == null) CURRENT.remove();
        else CURRENT.set(previous);
    }
}
