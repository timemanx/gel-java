package com.geldata.driver.util;

import io.netty.util.ReferenceCounted;
import org.jetbrains.annotations.NotNull;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.function.Supplier;

public class ComposableUtil {
    @FunctionalInterface
    private interface CleanupAction {
        void run() throws Exception;
    }

    public static <T, U extends CompletionStage<T>> CompletableFuture<T> exceptionallyCompose(@NotNull CompletionStage<T> a, @NotNull Function<Throwable, U> f) {
        return CompletableFuture.completedFuture(null)
                .thenCompose(v -> a
                        .thenApply(CompletableFuture::completedFuture)
                        .exceptionally(e -> f.apply(e).toCompletableFuture())
                )
                .thenCompose(v -> v);
    }

    private static <T> CompletionStage<T> composeWithCleanup(
            @NotNull Supplier<? extends CompletionStage<T>> composed,
            @NotNull CleanupAction cleanup
    ) {
        final CompletionStage<T> stage;

        try {
            stage = composed.get();
        } catch (Throwable error) {
            var result = new CompletableFuture<T>();

            try {
                cleanup.run();
            } catch (Exception cleanupError) {
                error.addSuppressed(cleanupError);
            }

            result.completeExceptionally(error);
            return result;
        }

        var result = new CompletableFuture<T>();

        stage.whenComplete((value, error) -> {
            try {
                cleanup.run();
            } catch (Exception cleanupError) {
                if (error != null) {
                    error.addSuppressed(cleanupError);
                    result.completeExceptionally(error);
                } else {
                    result.completeExceptionally(cleanupError);
                }

                return;
            }

            if (error != null) {
                result.completeExceptionally(error);
            } else {
                result.complete(value);
            }
        });

        return result;
    }

    public static <T, U extends CompletionStage<T>, V extends AutoCloseable> CompletionStage<T> composeWith(
            @NotNull V with,
            @NotNull Function<V, U> composed
    ) {
        return composeWithCleanup(() -> composed.apply(with), with::close);
    }

    public static <T, U extends CompletionStage<T>, V extends ReferenceCounted> CompletionStage<T> composeWith(
            @NotNull V with,
            @NotNull Function<V, U> composed
    ) {
        return composeWithCleanup(() -> composed.apply(with), () -> with.release());
    }

    public static <T, U extends CompletionStage<T>, V extends AutoCloseable, W extends CompletionStage<V>>
    CompletionStage<T> composeWith(
            @NotNull W with,
            @NotNull Function<V, U> composed
    ) {
        return with.thenCompose(r -> composeWith(r, composed));
    }
}
