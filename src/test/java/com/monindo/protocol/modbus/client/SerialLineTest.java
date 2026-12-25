package com.monindo.protocol.modbus.client;

import static com.monindo.protocol.modbus.client.TestSupport.failure;
import static com.monindo.protocol.modbus.client.TestSupport.get;
import static com.monindo.protocol.modbus.client.TestSupport.on;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.monindo.protocol.modbus.Delivery;
import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.ModbusTimeoutException;
import com.monindo.protocol.modbus.Received;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.serial.Parity;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** What several slaves of one line can do to each other, and what the line tells about a silent slave. */
@Timeout(60)
class SerialLineTest {

    private static final UnitId ONE = new UnitId(1);
    private static final UnitId TWO = new UnitId(2);
    private static final UnitId THREE = new UnitId(3);

    private final FakeBus bus = new FakeBus();

    /** A channel can block in native code: this must not hold the carrier of the virtual threads. */
    @Test
    void noCallOfAChannelIsOnAVirtualThread() throws Exception {
        bus.slave(1);
        CompletableFuture<Void> done = new CompletableFuture<>();
        Thread.startVirtualThread(() -> {
            try (ModbusClient client = on(bus).build()) {
                get(client.connect());
                get(client.readHoldingRegisters(ONE, 0, 1));
                done.complete(null);
            } catch (Exception e) {
                done.completeExceptionally(e);
            }
        });
        get(done);
        TestSupport.await(() -> bus.open.get() == 0);
        assertThat(bus.calls).contains("open", "read", "write", "close", "drain", "discardInput", "transmit");
        assertThat(bus.virtualCalls).isEmpty();
    }

    private ModbusTimeoutException silence(ModbusClient client) {
        ModbusTimeoutException failure = (ModbusTimeoutException) failure(client.readHoldingRegisters(ONE, 0, 1));
        assertThat(failure.delivery()).isEqualTo(Delivery.UNKNOWN);
        return failure;
    }

    @Test
    void aTimeOutTellsWhatTheLineBrought() throws Exception {
        FakeBus.Slave slave = bus.slave(1);
        try (ModbusClient client = on(bus).requestTimeout(Duration.ofMillis(300)).build()) {
            get(client.connect());
            slave.silent = true;
            assertThat(silence(client)).hasMessage("no answer within 300 ms")
                    .satisfies(e -> assertThat(e.received()).isEmpty());
            slave.silent = false;

            slave.damage = frame -> {
                frame[frame.length - 1] ^= 1;
                return frame;
            };
            assertThat(silence(client)).hasMessageContaining("a frame with a wrong check")
                    .satisfies(e -> assertThat(e.received()).containsExactly(Received.WRONG_CHECK));

            slave.damage = frame -> new byte[] {(byte) 0xFF, 0, (byte) 0xFE};
            assertThat(silence(client)).hasMessageContaining("bytes that are not a valid frame")
                    .satisfies(e -> assertThat(e.received()).containsExactly(Received.INVALID_BYTES));

            slave.damage = frame -> com.monindo.protocol.modbus.codec.RtuFramer.encode(TWO,
                    new byte[] {3, 2, 0, 7});
            assertThat(silence(client)).hasMessageContaining("a frame from another unit")
                    .satisfies(e -> assertThat(e.received()).containsExactly(Received.OTHER_UNIT));

            // A bad frame does not end the wait: a valid reply can follow.
            slave.damage = frame -> {
                byte[] both = Arrays.copyOf(new byte[] {1, 3, 2, 0, 0, 9, 9}, 7 + frame.length);
                System.arraycopy(frame, 0, both, 7, frame.length);
                return both;
            };
            assertThat(get(client.readHoldingRegisters(ONE, 0, 1))).isEqualTo(RegisterValues.of(0));
            assertThat(client.statistics().unit(ONE).count(DiagnosticEvent.Type.TIMEOUT)).isEqualTo(4);
            assertThat(client.statistics().unit(TWO).requests()).isZero();
        }
    }

    /** Each attempt of a read can bring something else: the failure tells all of it. */
    @Test
    void theEvidenceOfAllAttemptsIsKept() throws Exception {
        FakeBus.Slave slave = bus.slave(1);
        slave.damage = frame -> {
            slave.silent = true;
            frame[frame.length - 1] ^= 1;
            return frame;
        };
        try (ModbusClient client = on(bus).requestTimeout(Duration.ofMillis(200)).readRetries(1).build()) {
            get(client.connect());
            assertThat(silence(client).received()).containsExactly(Received.WRONG_CHECK);
            assertThat(bus.requests).hasSize(2);
        }
    }

    /** The time behind a slow slave does not use the time that the next slave has to answer. */
    @Test
    void theResponseTimeStartsWhenTheRequestWasSent() throws Exception {
        bus.slave(1).delayMillis = 600;
        bus.slave(2).delayMillis = 50;
        bus.slave(3).silent = true;
        try (ModbusClient client = on(bus).requestTimeout(Duration.ofSeconds(5)).build()) {
            get(client.connect());
            UnitOptions quick = UnitOptions.builder().responseTimeout(Duration.ofMillis(250)).build();
            var slow = client.readHoldingRegisters(ONE, 0, 1);
            var behind = client.unit(TWO, quick).readHoldingRegisters(0, 1);
            get(slow);
            get(behind);
            long start = System.nanoTime();
            assertThat(failure(client.unit(THREE, quick).readHoldingRegisters(0, 1)))
                    .hasMessageStartingWith("no answer within 250 ms after the request");
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofMillis(240),
                    Duration.ofMillis(1500));
        }
    }

    /** A request that ends in the queue was not sent, and the failure promises it. */
    @Test
    void theRequestTimeStillEndsARequestThatWaits() throws Exception {
        bus.slave(1).delayMillis = 800;
        bus.slave(2);
        try (ModbusClient client = on(bus).requestTimeout(Duration.ofSeconds(3)).build();
                ModbusClient other = on(new FakeBus()).build()) {
            get(client.connect());
            var slow = client.readHoldingRegisters(ONE, 0, 1);
            Pending<Void> waiting = new Pending<>(TWO, new com.monindo.protocol.modbus.codec.ModbusRequest
                    .WriteSingleRegister(0, 1), r -> null,
                    new Limits(Duration.ofMillis(200), null, 0, java.util.Set.of(), false,
                            RegisterWrites.BOTH), null, null);
            assertThat(failure(client.submit(waiting))).isInstanceOf(ModbusTimeoutException.class)
                    .hasMessageContaining("the request was not sent")
                    .satisfies(e -> assertThat(e.delivery()).isEqualTo(Delivery.NOT_SENT));
            get(slow);
            assertThat(bus.requests).extracting(FakeBus.Request::unit).containsExactly(1);
            assertThat(failure(other.readHoldingRegisters(ONE, 0, 1)).delivery()).isEqualTo(Delivery.NOT_SENT);
        }
    }

    /** One unit is silent, one is slow and one is good: the good one keeps its rhythm between the time-outs. */
    @Test
    void aGoodUnitKeepsItsRhythmNextToASilentOne() throws Exception {
        bus.slave(1).silent = true;
        bus.slave(2).delayMillis = 60;
        bus.slave(3);
        AtomicBoolean stop = new AtomicBoolean();
        List<Long> gaps = new ArrayList<>();
        try (FakeDevice device = new FakeDevice();
                ModbusClient tcp = ModbusClient.tcp("127.0.0.1", device.port()).build();
                ModbusClient client = on(bus).requestTimeout(Duration.ofSeconds(10))
                        .responseTimeout(Duration.ofMillis(150)).build()) {
            get(tcp.connect());
            get(client.connect());
            Thread bad = loop(stop, () -> client.readHoldingRegisters(ONE, 0, 1));
            Thread slow = loop(stop, () -> client.readHoldingRegisters(TWO, 0, 1));
            Thread other = loop(stop, () -> tcp.readHoldingRegisters(ONE, 0, 1));
            for (int i = 0; i < 12; i++) {
                long start = System.nanoTime();
                get(client.readHoldingRegisters(THREE, 0, 1));
                gaps.add(Duration.ofNanos(System.nanoTime() - start).toMillis());
            }
            stop.set(true);
            bad.join();
            slow.join();
            other.join();
            // At most the silent unit, its settling and the slow unit are before it.
            assertThat(gaps).allMatch(gap -> gap < 1000);
            assertThat(client.statistics().unit(THREE).successes()).isEqualTo(12);
            assertThat(client.statistics().unit(ONE).successes()).isZero();
            assertThat(client.statistics().unit(TWO).count(DiagnosticEvent.Type.TIMEOUT)).isZero();
            assertThat(tcp.statistics().successes()).isGreaterThan(100);
        }
    }

    private static Thread loop(AtomicBoolean stop, java.util.function.Supplier<java.util.concurrent.CompletionStage<?>>
            call) {
        return Thread.startVirtualThread(() -> {
            while (!stop.get()) {
                try {
                    get(call.get());
                } catch (Exception e) {
                    // The silent unit fails each time.
                }
            }
        });
    }

    @Test
    void theSilenceBeforeARequestAppliesToEachUnit() throws Exception {
        bus.slave(1);
        bus.slave(2);
        try (ModbusClient client = on(bus).silenceBeforeRequest(Duration.ofMillis(120)).build()) {
            get(client.connect());
            get(client.readHoldingRegisters(ONE, 0, 1));
            get(client.readHoldingRegisters(TWO, 0, 1));
            get(client.readHoldingRegisters(ONE, 0, 1));
        }
        for (int i = 1; i < 3; i++) {
            assertThat(bus.requests.get(i).nanos() - bus.requests.get(i - 1).nanos())
                    .isGreaterThanOrEqualTo(Duration.ofMillis(119).toNanos());
        }
    }

    /** The echo of a write is equal to its confirmation. Without the setting, an absent slave looks present. */
    @Test
    @Tag("security")
    void anEchoLooksLikeAConfirmationUnlessItIsRemoved() throws Exception {
        bus.echo = true;
        bus.slave(1);
        for (boolean removed : new boolean[] {false, true}) {
            try (ModbusClient client = on(bus).requestTimeout(Duration.ofMillis(300)).localEcho(removed).build()) {
                get(client.connect());
                List<java.util.concurrent.CompletionStage<Void>> writes = List.of(
                        client.writeSingleCoil(TWO, 1, true), client.writeSingleRegister(TWO, 1, 5),
                        client.maskWriteRegister(TWO, 1, 1, 2));
                for (var write : writes) {
                    if (removed) {
                        ModbusTimeoutException absent = (ModbusTimeoutException) failure(write);
                        assertThat(absent.received()).isEmpty();
                    } else {
                        get(write);
                    }
                }
                if (removed) {
                    get(client.writeSingleRegister(ONE, 1, 5));
                    assertThat(bus.slave(1).holding[1]).isEqualTo(5);
                    assertThat(get(client.readHoldingRegisters(ONE, 1, 1))).isEqualTo(RegisterValues.of(5));
                }
            }
        }
        // The setting on a line without an echo: a time-out, never a false success.
        bus.echo = false;
        try (ModbusClient client = on(bus).requestTimeout(Duration.ofMillis(300)).localEcho(true).build()) {
            get(client.connect());
            assertThat(failure(client.writeSingleRegister(ONE, 1, 6))).isInstanceOf(ModbusTimeoutException.class);
            assertThat(get(client.readHoldingRegisters(ONE, 1, 1))).isEqualTo(RegisterValues.of(6));
        }
    }

    @Test
    void theLineSettingsAreChecked() {
        SerialSettings seven = new SerialSettings(9600, 7, Parity.EVEN, 1);
        assertThatIllegalArgumentException().isThrownBy(() -> ModbusClient.serial(bus::channel, SerialMode.RTU, seven))
                .withMessageContaining("8 data bits");
        ModbusClient.serial(bus::channel, SerialMode.ASCII, seven).build().close();
        ModbusClient.serial(bus::channel, SerialMode.RTU, SerialSettings.of(110, Parity.NONE)).build().close();
        ModbusClient.Builder tcp = ModbusClient.tcp("192.0.2.1");
        assertThatIllegalStateException().isThrownBy(() -> tcp.localEcho(true));
        assertThatIllegalStateException().isThrownBy(() -> tcp.silenceBeforeRequest(Duration.ZERO));
        assertThatIllegalStateException().isThrownBy(() -> on(bus).addressResolver(host -> null));
        try (ModbusClient client = on(bus).build()) {
            assertThatIllegalArgumentException().isThrownBy(() -> client.unit(ONE,
                    UnitOptions.builder().tolerate(ClientTolerance.PROTOCOL_ID).build()));
            client.unit(ONE, UnitOptions.builder().tolerate(ClientTolerance.EXTRA_DATA).build());
        }
    }

    @Test
    void aLineThatDoesNotOpenAtFirstOpensForTheNextRequest() throws Exception {
        bus.slave(1);
        bus.failOpen = true;
        for (boolean reconnect : new boolean[] {true, false}) {
            bus.failOpen = true;
            try (ModbusClient client = on(bus).autoReconnect(reconnect).build()) {
                assertThat(failure(client.connect())).hasRootCauseMessage("scripted open failure")
                        .satisfies(e -> assertThat(e.delivery()).isEqualTo(Delivery.NOT_SENT));
                bus.failOpen = false;
                if (reconnect) {
                    get(client.readHoldingRegisters(ONE, 0, 1));
                } else {
                    assertThat(failure(client.readHoldingRegisters(ONE, 0, 1)))
                            .isInstanceOf(ModbusConnectionException.class);
                    get(client.connect());
                    get(client.readHoldingRegisters(ONE, 0, 1));
                }
            }
        }
    }

    @Test
    void aFailedWriteOnTheLineIsNotKnown() throws Exception {
        bus.slave(1);
        try (ModbusClient client = on(bus).build()) {
            get(client.connect());
            bus.failWrite = true;
            assertThat(failure(client.writeSingleRegister(ONE, 0, 1)).delivery()).isEqualTo(Delivery.UNKNOWN);
            bus.failWrite = false;
            bus.failOpen = true;
            assertThat(failure(client.writeSingleRegister(ONE, 0, 1)).delivery()).isEqualTo(Delivery.NOT_SENT);
        }
    }

    /** The worker is the only thread of the line: an error of a native library must reach the caller, not end it. */
    @Test
    void aNativeLibraryThatDoesNotLoadIsAFailedConnection() throws Exception {
        bus.slave(1);
        UnsatisfiedLinkError error = new UnsatisfiedLinkError("no native library");
        AtomicBoolean broken = new AtomicBoolean(true);
        try (ModbusClient client = ModbusClient.serial(() -> {
            if (broken.get()) {
                throw error;
            }
            return bus.channel();
        }, SerialMode.RTU, SerialSettings.of(115200, Parity.EVEN)).build()) {
            assertThat(failure(client.connect())).hasRootCause(error);
            assertThat(failure(client.readHoldingRegisters(ONE, 0, 1))).hasRootCause(error);
            broken.set(false);
            get(client.readHoldingRegisters(ONE, 0, 1));
        }
    }
}
