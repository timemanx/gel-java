package com.geldata.driver.internal;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.geldata.driver.Capabilities;
import com.geldata.driver.Transaction;
import com.geldata.driver.TransactionSettings;
import com.geldata.driver.TransactionState;
import com.geldata.driver.abstractions.QueryDelegate;
import com.geldata.driver.clients.TransactableClient;
import com.geldata.driver.datatypes.Json;
import com.geldata.driver.exceptions.GelException;
import com.geldata.driver.exceptions.TransactionException;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

public final class TransactionImpl implements Transaction {
    private static final Logger logger = LoggerFactory.getLogger(com.geldata.driver.Transaction.class);
    private final TransactableClient client;
    private final TransactionSettings settings;

    private final @NotNull Semaphore semaphore;

    public TransactionImpl(TransactableClient client, TransactionSettings settings) {
        this.client = client;
        this.settings = settings;
        this.semaphore = new Semaphore(1);
    }

    public <T> CompletionStage<T> run(@NotNull Function<com.geldata.driver.Transaction, CompletionStage<T>> func) {
        return start()
                .thenCompose((v) -> queryWithRollback(func))
                .thenCompose(this::commitAndReturn);
    }

    private <T> CompletionStage<T> queryWithRollback(@NotNull Function<com.geldata.driver.Transaction, CompletionStage<T>> func) {
        var queryResult = new CompletableFuture<T>();

        final CompletionStage<T> queryStage;
        try {
            queryStage = func.apply(this);
        } catch (Throwable error) {
            rollbackAndPropagate(queryResult, error);
            return queryResult;
        }

        queryStage.whenComplete((result, error) -> {
            if (error == null) {
                queryResult.complete(result);
                return;
            }

            rollbackAndPropagate(queryResult, error);
        });

        return queryResult;
    }

    private <T> CompletionStage<T> commitAndReturn(T result) {
        var commitResult = new CompletableFuture<T>();

        commit().whenComplete((ignored, error) -> {
            if (error == null) {
                commitResult.complete(result);
                return;
            }

            var commitError = unwrapCompletionException(error);
            logger.error("Exception in transaction commit", commitError);
            commitResult.completeExceptionally(commitError);
        });

        return commitResult;
    }

    private CompletionStage<Void> start() {
        return this.client.startTransaction(settings.getIsolation(), settings.isReadOnly(), settings.isDeferrable());
    }

    private CompletionStage<Void> commit() {
        return this.client.commit();
    }

    private CompletionStage<Void> rollback() {
        return this.client.rollback();
    }

    private static Throwable unwrapCompletionException(Throwable error) {
        return error instanceof CompletionException && error.getCause() != null
                ? error.getCause()
                : error;
    }

    private <T> void rollbackAndPropagate(CompletableFuture<T> result, Throwable error) {
        var queryError = unwrapCompletionException(error);
        logger.warn("Exception in transaction query", queryError);
        rollback().whenComplete((ignored, rollbackError) -> {
            if (rollbackError != null) {
                queryError.addSuppressed(unwrapCompletionException(rollbackError));
            }

            result.completeExceptionally(queryError);
        });
    }


    private <T, U> CompletionStage<U> executeTransactionStep(
            Class<T> cls,
            String query,
            @Nullable Map<String, Object> args,
            EnumSet<Capabilities> capabilities,
            @NotNull AtomicInteger attempts,
            @NotNull QueryDelegate<T, U> delegate
    ) {
        return CompletableFuture.completedFuture(null)
                .thenCompose((v) ->
                        delegate.run(cls, query, args, capabilities)
                                .thenApply(t -> (CompletionStage<U>)CompletableFuture.completedFuture(t))
                                .exceptionally(e -> {
                                    var queryError = unwrapCompletionException(e);
                                    if(queryError instanceof GelException) {
                                        if(((GelException) queryError).shouldRetry) {

                                            if(attempts.getAndIncrement() <= settings.getRetryAttempts()) {
                                                return executeTransactionStep(cls, query, args, capabilities, attempts, delegate);
                                            }
                                        }
                                    }

                                    return CompletableFuture.failedFuture(
                                            new TransactionException(
                                                    "Transaction failed after " + settings.getRetryAttempts() + " attempt(s)",
                                                    queryError
                                            )
                                    );
                                })
                ).thenCompose(v -> v)
                .whenComplete((result, error) -> {
                    semaphore.release();  // Release in both success and failure cases
                });
    }

    private <T, U> CompletionStage<U> executeTransaction(
            Class<T> cls,
            String query,
            @Nullable Map<String, Object> args,
            EnumSet<Capabilities> capabilities,
            @NotNull QueryDelegate<T, U> delegate
    ) {
        final AtomicInteger attempts = new AtomicInteger();

        return CompletableFuture.runAsync(() -> {
            try {
                semaphore.acquire();
            } catch (InterruptedException e) {
                throw new CompletionException(e);
            }
        }).thenCompose((v) -> executeTransactionStep(cls, query, args, capabilities, attempts, delegate));
    }

    @Override
    public TransactionState getState() {
        return client.getTransactionState();
    }

    @Override
    public CompletionStage<Void> execute(@NotNull String query, @Nullable Map<String, Object> args, EnumSet<Capabilities> capabilities) {
        return executeTransaction(Void.class, query, args, capabilities, (c, q, a, ca) -> client.execute(q, a, ca));
    }

    @Override
    public <T> CompletionStage<List<T>> query(@NotNull Class<T> cls, @NotNull String query, @Nullable Map<String, Object> args, @NotNull EnumSet<Capabilities> capabilities) {
        return executeTransaction(cls, query, args, capabilities, client::query);
    }

    @Override
    public <T> CompletionStage<T> querySingle(@NotNull Class<T> cls, @NotNull String query, @Nullable Map<String, Object> args, @NotNull EnumSet<Capabilities> capabilities) {
        return executeTransaction(cls, query, args, capabilities, client::querySingle);
    }

    @Override
    public <T> CompletionStage<T> queryRequiredSingle(@NotNull Class<T> cls, @NotNull String query, @Nullable Map<String, Object> args, @NotNull EnumSet<Capabilities> capabilities) {
        return executeTransaction(cls, query, args, capabilities, client::queryRequiredSingle);
    }

    @Override
    public CompletionStage<Json> queryJson(@NotNull String query, @Nullable Map<String, Object> args, @NotNull EnumSet<Capabilities> capabilities) {
        return executeTransaction(Json.class, query, args, capabilities,
                (c, q, a, ca) -> client.queryJson(q, a, ca)
        );
    }

    @Override
    public CompletionStage<List<Json>> queryJsonElements(@NotNull String query, @Nullable Map<String, Object> args, @NotNull EnumSet<Capabilities> capabilities) {
        return executeTransaction(Json.class, query, args, capabilities,
                (c, q, a, ca) -> client.queryJsonElements(q, a, ca)
        );
    }
}
