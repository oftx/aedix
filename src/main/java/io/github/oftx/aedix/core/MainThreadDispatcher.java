package io.github.oftx.aedix.core;

import java.util.function.Supplier;

/**
 * Abstraction for executing world/client operations safely on the Minecraft main thread.
 * Allows pure-Java unit tests to run synchronously without a Minecraft runtime.
 */
@FunctionalInterface
public interface MainThreadDispatcher {

    <T> T callOnMainThread(Supplier<T> task, long timeoutMs);

    static MainThreadDispatcher direct() {
        return new MainThreadDispatcher() {
            @Override
            public <T> T callOnMainThread(Supplier<T> task, long timeoutMs) {
                return task.get();
            }
        };
    }
}
