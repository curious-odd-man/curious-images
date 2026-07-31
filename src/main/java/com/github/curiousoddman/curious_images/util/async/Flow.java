package com.github.curiousoddman.curious_images.util.async;

import javafx.application.Platform;
import lombok.RequiredArgsConstructor;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

@RequiredArgsConstructor
public class Flow {
    private static final Executor BACKGROUND_EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();
    private static final Executor FX_EXECUTOR         = Platform::runLater;

    public static Flow begin() {
        return new Flow();
    }

    public <T> Step<T> bg(Supplier<T> supplier) {
        return new Step<>(CompletableFuture.supplyAsync(supplier, BACKGROUND_EXECUTOR));
    }

    public Step<Void> bg(Runnable runnable) {
        return bg(() -> {
            runnable.run();
            return null;
        });
    }

    @RequiredArgsConstructor
    public static final class Step<T> {
        private final CompletableFuture<T> future;

        public Step<T> fx(Consumer<T> consumer) {
            return new Step<>(
                    future.thenApplyAsync(value -> {
                        consumer.accept(value);
                        return value;
                    }, FX_EXECUTOR)
            );
        }

        public Step<T> fx(Runnable runnable) {
            return fx(v -> runnable.run());
        }

        public <R> Step<R> bg(Function<T, R> function) {
            return new Step<>(future.thenApplyAsync(function, BACKGROUND_EXECUTOR));
        }

        public <R> Step<R> bg(Supplier<R> supplier) {
            return bg(ignored -> supplier.get());
        }

        public <R> Step<R> bgAsync(Function<T, CompletionStage<R>> function) {
            return new Step<>(future.thenComposeAsync(function, BACKGROUND_EXECUTOR));
        }

        public <R> Step<R> map(Function<T, R> mapper) {
            return new Step<>(future.thenApply(mapper));
        }

        /**
         * Terminal UI error handler.
         */
        public CompletableFuture<T> onError(Consumer<Throwable> handler) {
            return future.exceptionally(ex -> {
                FX_EXECUTOR.execute(() -> handler.accept(ex));
                return null;
            });
        }

        public CompletableFuture<T> run() {
            return future;
        }
    }
}