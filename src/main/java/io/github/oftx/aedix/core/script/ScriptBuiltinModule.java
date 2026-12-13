package io.github.oftx.aedix.core.script;

import java.util.List;
import java.util.Map;

/**
 * Pluggable built-in function module for {@link AedixScriptEngine}.
 * Keeps the core VM small and lets new domain primitives be added, evaluated, or removed cleanly.
 */
@FunctionalInterface
public interface ScriptBuiltinModule {

    @FunctionalInterface
    interface BuiltinFn {
        Object invoke(ScriptContext ctx, List<Object> args);
    }

    void register(Map<String, BuiltinFn> registry);
}
