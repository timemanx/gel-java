package com.geldata.driver.binary.duplexers;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import com.geldata.driver.binary.protocol.ProtocolProvider;
import com.geldata.driver.binary.protocol.Receivable;
import com.geldata.driver.binary.protocol.Sendable;
import com.geldata.driver.exceptions.GelException;

import javax.naming.OperationNotSupportedException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

import static com.geldata.driver.util.ComposableUtil.composeWith;

public abstract class Duplexer {
    public abstract ProtocolProvider getProtocolProvider();
    public abstract void reset();
    public abstract boolean isConnected();

    public abstract CompletionStage<Void> disconnect();
    public abstract CompletionStage<Receivable> readNext();
    public abstract CompletionStage<Void> send(Sendable packet, @Nullable Sendable... packets);
    public abstract CompletionStage<Void> duplex(
            DuplexCallback func,
            @NotNull Sendable packet,
            @Nullable Sendable... packets
    );

    public final CompletionStage<Void> send(Sendable packet) {
        return this.send(packet, (Sendable[]) null);
    }

    public final CompletionStage<Void> duplex(
            @NotNull Sendable packet,
            DuplexCallback func
    ) {
        return this.duplex(func, packet);
    }

    public final CompletionStage<Void> duplexAndSync(
            @NotNull Sendable packet,
            DuplexCallback func
    ) {
        return duplex(func, packet, getProtocolProvider().sync());
    }

    public final CompletionStage<Receivable> duplexSingle(Sendable packet) {
        return send(packet).thenCompose(v -> readNext());
    }

    protected final CompletionStage<Void> closeAfterSend(
            @NotNull Supplier<? extends CompletionStage<Void>> sendAction,
            @NotNull Sendable packet,
            @Nullable Sendable... packets
    ) {
        return composeWith(new SendableGroup(packet, packets), ignored -> sendAction.get());
    }

    @FunctionalInterface
    public interface DuplexCallback {
        CompletionStage<Void> process(DuplexResult result)
        throws GelException, OperationNotSupportedException;
    }

    public static class DuplexResult {
        public final Receivable packet;

        private final CompletableFuture<Void> promise;

        public DuplexResult(Receivable packet, CompletableFuture<Void> promise) {
            this.packet = packet;
            this.promise = promise;
        }


        public void finishDuplexing() {
            promise.complete(null);
        }

        public void finishExceptionally(Throwable err) {
            promise.completeExceptionally(err);
        }
        public <T>  void finishExceptionally(T p, @NotNull Function<T, Throwable> exceptionFactory) {
            promise.completeExceptionally(exceptionFactory.apply(p));
        }
        public <T, U>  void finishExceptionally(T p1, U p2, @NotNull BiFunction<T, U, Throwable> exceptionFactory) {
            promise.completeExceptionally(exceptionFactory.apply(p1, p2));
        }

    }

    private static final class SendableGroup implements AutoCloseable {
        private final Sendable packet;
        private final @Nullable Sendable[] packets;

        private SendableGroup(@NotNull Sendable packet, @Nullable Sendable... packets) {
            this.packet = packet;
            this.packets = packets;
        }

        @Override
        public void close() throws Exception {
            Exception firstError = close(packet, null);

            if (packets != null) {
                for (var additionalPacket : packets) {
                    firstError = close(additionalPacket, firstError);
                }
            }

            if (firstError != null) {
                throw firstError;
            }
        }

        private static @Nullable Exception close(@Nullable Sendable sendable, @Nullable Exception firstError) {
            if (sendable == null) {
                return firstError;
            }

            try {
                sendable.close();
            } catch (Exception error) {
                if (firstError == null) {
                    return error;
                }

                firstError.addSuppressed(error);
            }

            return firstError;
        }
    }
}
