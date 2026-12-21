package com.geldata.driver.binary;

import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import com.geldata.driver.Capabilities;
import com.geldata.driver.binary.duplexers.Duplexer;
import com.geldata.driver.binary.protocol.ClientMessageType;
import com.geldata.driver.binary.protocol.ParseResult;
import com.geldata.driver.binary.protocol.ProtocolProvider;
import com.geldata.driver.binary.protocol.QueryParameters;
import com.geldata.driver.binary.protocol.Receivable;
import com.geldata.driver.binary.protocol.Sendable;
import com.geldata.driver.binary.protocol.common.Cardinality;
import com.geldata.driver.binary.protocol.common.CompilationFlags;
import com.geldata.driver.binary.protocol.common.IOFormat;
import com.geldata.driver.binary.protocol.v1.V1ProtocolProvider;
import com.geldata.driver.binary.protocol.v1.sendables.Execute;
import com.geldata.driver.binary.protocol.v1.sendables.Parse;

import javax.naming.OperationNotSupportedException;
import java.util.EnumSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;

import static com.geldata.driver.util.ComposableUtil.composeWith;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class ResourceLifecycleTests {
    @Test
    public void composeWithClosesAutoCloseableOnFailure() {
        var closeable = new TrackingCloseable();
        var error = new IllegalStateException("boom");

        var thrown = assertThrows(
                ExecutionException.class,
                () -> composeWith(closeable, ignored -> CompletableFuture.failedFuture(error)).toCompletableFuture().get()
        );

        assertThat(thrown.getCause()).isSameAs(error);
        assertThat(closeable.closed).isTrue();
    }

    @Test
    public void composeWithReleasesReferenceCountedOnFailure() {
        var buffer = Unpooled.buffer();
        buffer.writeByte(1);
        var error = new IllegalStateException("boom");

        var thrown = assertThrows(
                ExecutionException.class,
                () -> composeWith(buffer, ignored -> CompletableFuture.failedFuture(error)).toCompletableFuture().get()
        );

        assertThat(thrown.getCause()).isSameAs(error);
        assertThat(buffer.refCnt()).isZero();
    }

    @Test
    public void parseRetainsSharedStateUntilSendCompletes() {
        var stateBuffer = Unpooled.buffer();
        stateBuffer.writeByte(1);

        var parse = new Parse(
                EnumSet.of(Capabilities.READ_ONLY),
                EnumSet.of(CompilationFlags.NONE),
                IOFormat.BINARY,
                Cardinality.ONE,
                "select 1",
                0L,
                UUID.randomUUID(),
                stateBuffer
        );

        assertThat(stateBuffer.refCnt()).isEqualTo(2);

        parse.close();

        assertThat(stateBuffer.refCnt()).isEqualTo(1);
        stateBuffer.release();
    }

    @Test
    public void executeReleasesOwnedParameterBufferButKeepsSharedStateOwnership() {
        var stateBuffer = Unpooled.buffer();
        stateBuffer.writeByte(1);
        var parameterBuffer = Unpooled.buffer();
        parameterBuffer.writeByte(2);

        var execute = new Execute(
                EnumSet.of(Capabilities.READ_ONLY),
                EnumSet.of(CompilationFlags.NONE),
                0L,
                IOFormat.BINARY,
                Cardinality.ONE,
                "select 1",
                UUID.randomUUID(),
                stateBuffer,
                UUID.randomUUID(),
                UUID.randomUUID(),
                parameterBuffer
        );

        assertThat(stateBuffer.refCnt()).isEqualTo(2);
        assertThat(parameterBuffer.refCnt()).isEqualTo(1);

        execute.close();

        assertThat(stateBuffer.refCnt()).isEqualTo(1);
        assertThat(parameterBuffer.refCnt()).isZero();
        stateBuffer.release();
    }

    @Test
    public void closeAfterSendClosesPacketsAndProtocolStateReleasesOwnedState() throws Exception {
        var duplexer = new TestDuplexer();
        var packet = new TrackingSendable();
        var additionalPacket = new TrackingSendable();
        var error = new IllegalStateException("boom");

        var thrown = assertThrows(
                ExecutionException.class,
                () -> duplexer.closeAfter(CompletableFuture.failedFuture(error), packet, additionalPacket)
                        .toCompletableFuture()
                        .get()
        );

        assertThat(thrown.getCause()).isSameAs(error);
        assertThat(packet.closed).isTrue();
        assertThat(additionalPacket.closed).isTrue();

        var stateBuffer = Unpooled.buffer();
        stateBuffer.writeByte(1);
        var queryParameters = new QueryParameters(
                "select 1",
                null,
                EnumSet.of(Capabilities.READ_ONLY),
                Cardinality.ONE,
                IOFormat.BINARY,
                false
        );

        var state = new V1ProtocolProvider.ProtocolState(queryParameters, stateBuffer);

        state.close();

        assertThat(stateBuffer.refCnt()).isZero();
        assertThat(state.stateBuffer).isNull();
    }

    @Test
    public void parseResultClosesOwnedStateBuffer() {
        var stateBuffer = Unpooled.buffer();
        stateBuffer.writeByte(1);

        var parseResult = new ParseResult(
                null,
                null,
                UUID.randomUUID(),
                UUID.randomUUID(),
                stateBuffer,
                EnumSet.of(Capabilities.READ_ONLY),
                Cardinality.ONE
        );

        parseResult.close();

        assertThat(stateBuffer.refCnt()).isZero();
    }

    private static final class TrackingCloseable implements AutoCloseable {
        private boolean closed;

        @Override
        public void close() {
            closed = true;
        }
    }

    private static final class TrackingSendable extends Sendable {
        private boolean closed;

        private TrackingSendable() {
            super(ClientMessageType.SYNC);
        }

        @Override
        protected void buildPacket(PacketWriter writer) throws OperationNotSupportedException {
        }

        @Override
        protected int getDataSize() {
            return 0;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private static final class TestDuplexer extends Duplexer {
        private CompletionStage<Void> closeAfter(
                CompletionStage<Void> stage,
                Sendable packet,
                Sendable... packets
        ) {
            return closeAfterSend(() -> stage, packet, packets);
        }

        @Override
        public ProtocolProvider getProtocolProvider() {
            return null;
        }

        @Override
        public void reset() {
        }

        @Override
        public boolean isConnected() {
            return false;
        }

        @Override
        public CompletionStage<Void> disconnect() {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletionStage<Receivable> readNext() {
            return CompletableFuture.failedFuture(new UnsupportedOperationException());
        }

        @Override
        public CompletionStage<Void> send(Sendable packet, Sendable... packets) {
            return CompletableFuture.failedFuture(new UnsupportedOperationException());
        }

        @Override
        public CompletionStage<Void> duplex(DuplexCallback func, Sendable packet, Sendable... packets) {
            return CompletableFuture.failedFuture(new UnsupportedOperationException());
        }
    }
}
