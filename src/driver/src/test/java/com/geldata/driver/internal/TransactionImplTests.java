package com.geldata.driver.internal;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import com.geldata.driver.Capabilities;
import com.geldata.driver.TransactionIsolation;
import com.geldata.driver.TransactionSettings;
import com.geldata.driver.TransactionState;
import com.geldata.driver.clients.TransactableClient;
import com.geldata.driver.datatypes.Json;
import com.geldata.driver.exceptions.TransactionException;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class TransactionImplTests {
    @Test
    public void queryFailureRollsBackAndPropagatesFailure() {
        var client = new FakeTransactableClient();
        var queryFailure = new IllegalStateException("query failed");
        client.querySingleFailure = queryFailure;

        var error = assertThrows(
                CompletionException.class,
                () -> new TransactionImpl(client, TransactionSettings.DEFAULT)
                        .run(tx -> tx.querySingle(String.class, "select 'value'"))
                        .toCompletableFuture()
                        .join()
        );

        assertInstanceOf(TransactionException.class, error.getCause());
        assertSame(queryFailure, error.getCause().getCause());
        assertEquals(1, client.startCalls.get());
        assertEquals(1, client.rollbackCalls.get());
        assertEquals(0, client.commitCalls.get());
    }

    @Test
    public void commitFailurePropagatesFailure() {
        var client = new FakeTransactableClient();
        var commitFailure = new IllegalStateException("commit failed");
        client.commitFailure = commitFailure;

        var error = assertThrows(
                CompletionException.class,
                () -> new TransactionImpl(client, TransactionSettings.DEFAULT)
                        .run(tx -> CompletableFuture.completedFuture("ok"))
                        .toCompletableFuture()
                        .join()
        );

        assertSame(commitFailure, error.getCause());
        assertEquals(1, client.startCalls.get());
        assertEquals(0, client.rollbackCalls.get());
        assertEquals(1, client.commitCalls.get());
    }

    private static final class FakeTransactableClient implements TransactableClient {
        private final AtomicInteger startCalls = new AtomicInteger();
        private final AtomicInteger commitCalls = new AtomicInteger();
        private final AtomicInteger rollbackCalls = new AtomicInteger();

        private Throwable querySingleFailure;
        private Throwable commitFailure;

        @Override
        public TransactionState getTransactionState() {
            return TransactionState.NOT_IN_TRANSACTION;
        }

        @Override
        public CompletionStage<Void> startTransaction(TransactionIsolation isolation, boolean readonly, boolean deferrable) {
            startCalls.incrementAndGet();
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletionStage<Void> commit() {
            commitCalls.incrementAndGet();
            if (commitFailure != null) {
                return CompletableFuture.failedFuture(commitFailure);
            }
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletionStage<Void> rollback() {
            rollbackCalls.incrementAndGet();
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletionStage<Void> execute(
                @NotNull String query,
                @Nullable Map<String, Object> args,
                EnumSet<Capabilities> capabilities
        ) {
            return CompletableFuture.failedFuture(new UnsupportedOperationException());
        }

        @Override
        public <T> CompletionStage<List<T>> query(
                @NotNull Class<T> cls,
                @NotNull String query,
                @Nullable Map<String, Object> args,
                @NotNull EnumSet<Capabilities> capabilities
        ) {
            return CompletableFuture.completedFuture(Collections.emptyList());
        }

        @Override
        public <T> CompletionStage<T> querySingle(
                @NotNull Class<T> cls,
                @NotNull String query,
                @Nullable Map<String, Object> args,
                @NotNull EnumSet<Capabilities> capabilities
        ) {
            if (querySingleFailure != null) {
                return CompletableFuture.failedFuture(querySingleFailure);
            }
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public <T> CompletionStage<T> queryRequiredSingle(
                @NotNull Class<T> cls,
                @NotNull String query,
                @Nullable Map<String, Object> args,
                @NotNull EnumSet<Capabilities> capabilities
        ) {
            return querySingle(cls, query, args, capabilities);
        }

        @Override
        public CompletionStage<Json> queryJson(
                @NotNull String query,
                @Nullable Map<String, Object> args,
                @NotNull EnumSet<Capabilities> capabilities
        ) {
            return CompletableFuture.failedFuture(new UnsupportedOperationException());
        }

        @Override
        public CompletionStage<List<Json>> queryJsonElements(
                @NotNull String query,
                @Nullable Map<String, Object> args,
                @NotNull EnumSet<Capabilities> capabilities
        ) {
            return CompletableFuture.failedFuture(new UnsupportedOperationException());
        }

        @Override
        public void close() {
        }
    }
}
