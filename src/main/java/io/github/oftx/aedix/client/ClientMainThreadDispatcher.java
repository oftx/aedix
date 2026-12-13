package io.github.oftx.aedix.client;

import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixException.ErrorCode;
import io.github.oftx.aedix.core.MainThreadDispatcher;
import net.minecraft.client.Minecraft;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Marshals world and client state queries from MCP virtual threads onto the Minecraft client main thread.
 */
public final class ClientMainThreadDispatcher implements MainThreadDispatcher {

    @Override
    public <T> T callOnMainThread(Supplier<T> task, long timeoutMs) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.isSameThread()) {
            return task.get();
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        mc.execute(() -> {
            try {
                future.complete(task.get());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            future.cancel(true);
            throw new AedixException(ErrorCode.MAIN_THREAD_TIMEOUT,
                    "Timed out waiting for Minecraft client main thread after " + timeoutMs + "ms", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AedixException(ErrorCode.MAIN_THREAD_TIMEOUT, "Interrupted while waiting for main thread", ex);
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof AedixException aedixEx) {
                throw aedixEx;
            }
            if (ex.getCause() instanceof RuntimeException runtimeEx) {
                throw runtimeEx;
            }
            throw new RuntimeException(ex.getCause());
        }
    }
}
