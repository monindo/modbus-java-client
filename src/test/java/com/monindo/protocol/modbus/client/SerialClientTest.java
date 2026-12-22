package com.monindo.protocol.modbus.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.ModbusTimeoutException;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.AsciiFramer;
import com.monindo.protocol.modbus.codec.RtuFramer;
import com.monindo.protocol.modbus.kb.Requirement;
import com.monindo.protocol.modbus.serial.SerialChannel;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import com.monindo.protocol.modbus.serial.SocketSerialChannel;
import com.monindo.protocol.modbus.support.PipeChannel;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class SerialClientTest {

    private static final UnitId UNIT = new UnitId(1);

    private final List<DiagnosticEvent> events = new CopyOnWriteArrayList<>();
    private final PipeChannel[] line = PipeChannel.pair();
    private ModbusClient client;

    @AfterEach
    void stop() {
        client.close();
    }

    private ModbusClient connect(SerialMode mode, Duration timeout) throws Exception {
        client = ModbusClient.serial(() -> line[0], mode, SerialSettings.DEFAULT).requestTimeout(timeout)
                .listener(events::add).build();
        get(client.connect());
        return client;
    }

    private static <T> T get(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(20, TimeUnit.SECONDS);
    }

    private static Throwable failure(CompletionStage<?> stage) {
        return org.assertj.core.api.Assertions.catchThrowableOfType(ExecutionException.class, () -> get(stage))
                .getCause();
    }

    private byte[] sent() throws IOException {
        byte[] buffer = new byte[600];
        int count = line[1].read(buffer, 0, buffer.length, Duration.ofSeconds(5));
        return Arrays.copyOf(buffer, count);
    }

    private static byte[] rtu(int unit, String pdu) {
        return RtuFramer.encode(new UnitId(unit), HexFormat.of().parseHex(pdu));
    }

    @Test
    @Requirement({"REQ-SER-001", "REQ-SER-006"})
    void onlyTheAddressedSlaveCanAnswer() throws Exception {
        connect(SerialMode.RTU, Duration.ofSeconds(5));
        var first = client.readHoldingRegisters(UNIT, 0, 1);
        var second = client.readHoldingRegisters(UNIT, 1, 1);
        assertThat(sent()).isEqualTo(rtu(1, "0300000001"));
        // One transaction at a time.
        assertThat(line[1].read(new byte[8], 0, 8, Duration.ofMillis(100))).isZero();
        line[1].write(rtu(2, "03020063"));
        Thread.sleep(20);
        line[1].write(rtu(1, "03020001"));
        assertThat(get(first).get(0)).isOne();
        assertThat(sent()).isEqualTo(rtu(1, "0300010001"));
        line[1].write(rtu(1, "03020002"));
        assertThat(get(second).get(0)).isEqualTo(2);
        assertThat(client.statistics().count(DiagnosticEvent.Type.UNEXPECTED_REPLY)).isOne();
    }

    @Test
    @Tag("security")
    @Requirement("SEC-MATCH-001")
    void aLateReplyIsNotTheAnswerOfTheNextRequest() throws Exception {
        connect(SerialMode.RTU, Duration.ofMillis(400));
        var first = client.readHoldingRegisters(UNIT, 0, 1);
        assertThat(sent()).isEqualTo(rtu(1, "0300000001"));
        assertThat(failure(first)).isInstanceOf(ModbusTimeoutException.class);
        var second = client.readHoldingRegisters(UNIT, 1, 1);
        // The answer of the first request comes now, when the next request already waits. Nothing tells it apart.
        Thread.sleep(50);
        line[1].write(rtu(1, "03020001"));
        assertThat(sent()).isEqualTo(rtu(1, "0300010001"));
        line[1].write(rtu(1, "03020002"));
        assertThat(get(second).get(0)).isEqualTo(2);
    }

    /** The same through a gateway: the connection stays, and another device does not wait. */
    @Test
    @Tag("security")
    @Requirement("SEC-MATCH-001")
    void overTcpALateReplyIsDiscardedAndOtherDevicesDoNotWait() throws Exception {
        try (ServerSocket gateway = new ServerSocket(0, 4, InetAddress.getLoopbackAddress())) {
            gateway.setSoTimeout(10_000);
            client = ModbusClient.serial(() -> SocketSerialChannel.connectTo(
                    new InetSocketAddress(InetAddress.getLoopbackAddress(), gateway.getLocalPort()),
                    Duration.ofSeconds(2)), SerialMode.RTU, SerialSettings.DEFAULT)
                    .requestTimeout(Duration.ofSeconds(2)).listener(events::add).build();
            get(client.connect());
            try (Socket line2 = gateway.accept()) {
                line2.setSoTimeout(10_000);
                var first = client.readHoldingRegisters(UNIT, 0, 1);
                assertThat(line2.getInputStream().readNBytes(8)).isEqualTo(rtu(1, "0300000001"));
                assertThat(failure(first)).isInstanceOf(ModbusTimeoutException.class);
                long start = System.nanoTime();
                var other = client.readHoldingRegisters(new UnitId(2), 0, 1);
                assertThat(line2.getInputStream().readNBytes(8)).isEqualTo(rtu(2, "0300000001"));
                assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(800));
                line2.getOutputStream().write(rtu(2, "03020009"));
                assertThat(get(other).get(0)).isEqualTo(9);
            }
        }
    }

    @Test
    @Tag("security")
    @Requirement("SEC-AVAIL-001")
    void eachRetryOfAReadGoesOnTheLine() throws Exception {
        AtomicInteger sent = new AtomicInteger();
        AtomicBoolean late = new AtomicBoolean(true);
        SerialChannel silent = new SerialChannel() {
            @Override
            public void open(SerialSettings settings) {
            }

            @Override
            public int read(byte[] buffer, int offset, int length, Duration timeout) throws IOException {
                try {
                    // The first wait ends after the time limit of the request, as on a busy machine.
                    Thread.sleep(sent.get() == 1 && late.getAndSet(false) ? 1300 : timeout.toMillis());
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
                return 0;
            }

            @Override
            public void write(byte[] data) {
                sent.incrementAndGet();
            }

            @Override
            public void discardInput() {
            }

            @Override
            public void close() {
            }
        };
        client = ModbusClient.serial(() -> silent, SerialMode.RTU, SerialSettings.DEFAULT)
                .requestTimeout(Duration.ofSeconds(1)).readRetries(2).build();
        get(client.connect());
        assertThat(failure(client.readHoldingRegisters(UNIT, 0, 1))).isInstanceOf(ModbusTimeoutException.class);
        Thread.sleep(200);
        assertThat(sent).hasValue(3);
    }

    @Test
    void aBadFrameIsNotAnAnswer() throws Exception {
        connect(SerialMode.RTU, Duration.ofMillis(400));
        var stage = client.readHoldingRegisters(UNIT, 0, 1);
        sent();
        byte[] damaged = rtu(1, "03020001");
        damaged[damaged.length - 1] ^= 1;
        line[1].write(damaged);
        assertThat(failure(stage)).isInstanceOf(ModbusTimeoutException.class);
        assertThat(client.statistics().serialChecksumErrors()).isPositive();
        // A late answer is not taken for the next request.
        line[1].write(rtu(1, "03020063"));
        Thread.sleep(50);
        var next = client.readHoldingRegisters(UNIT, 0, 1);
        sent();
        line[1].write(rtu(1, "03020005"));
        assertThat(get(next).get(0)).isEqualTo(5);
    }

    @Test
    @Requirement({"REQ-SER-002", "REQ-SER-007", "SEC-RETRY-001"})
    void aBroadcastWriteWaitsTheTurnaroundAndGetsNoAnswer() throws Exception {
        connect(SerialMode.RTU, Duration.ofSeconds(5));
        long start = System.nanoTime();
        get(client.writeSingleRegister(UnitId.BROADCAST, 1, 3));
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(100));
        assertThat(sent()).isEqualTo(rtu(0, "0600010003"));
        assertThatIllegalArgumentException().isThrownBy(() -> client.readHoldingRegisters(UnitId.BROADCAST, 0, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> client.readHoldingRegisters(new UnitId(248), 0, 1));
    }

    @Test
    void asciiCarriesTheSameRequests() throws Exception {
        connect(SerialMode.ASCII, Duration.ofSeconds(5));
        var stage = client.readInputRegisters(UNIT, 8, 1);
        assertThat(sent()).isEqualTo(AsciiFramer.encode(UNIT, HexFormat.of().parseHex("0400080001")));
        line[1].write(AsciiFramer.encode(UNIT, HexFormat.of().parseHex("04020007")));
        assertThat(get(stage).get(0)).isEqualTo(7);
    }

    @Test
    void aFailedLineOpensAgain() throws Exception {
        connect(SerialMode.RTU, Duration.ofSeconds(5));
        line[0].failWrite = true;
        assertThat(failure(client.writeSingleRegister(UNIT, 1, 1))).isInstanceOf(ModbusConnectionException.class);
        assertThat(client.isConnected()).isFalse();
        line[0].failWrite = false;
        line[0].failOpen = true;
        assertThat(failure(client.writeSingleRegister(UNIT, 1, 1))).isInstanceOf(ModbusConnectionException.class);
        line[0].failOpen = false;
        // The line that was closed left an end mark in the pipe.
        line[0].discardInput();
        var stage = client.writeSingleRegister(UNIT, 1, 1);
        sent();
        line[0].discardInput();
        line[1].write(rtu(1, "0600010001"));
        stage.toCompletableFuture().handle((v, e) -> null).get(10, TimeUnit.SECONDS);
        assertThat(events).extracting(DiagnosticEvent::type).contains(DiagnosticEvent.Type.DISCONNECTED);
    }

    @Test
    void aLineThatDoesNotOpenFailsTheConnection() throws Exception {
        line[0].failOpen = true;
        client = ModbusClient.serial(() -> line[0], SerialMode.RTU, SerialSettings.DEFAULT).autoReconnect(false)
                .build();
        assertThat(failure(client.connect())).isInstanceOf(ModbusConnectionException.class);
        assertThat(client.isConnected()).isFalse();
    }
}
