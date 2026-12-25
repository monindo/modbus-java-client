package com.monindo.protocol.modbus.client;

import static com.monindo.protocol.modbus.client.TestSupport.failure;
import static com.monindo.protocol.modbus.client.TestSupport.get;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.monindo.protocol.modbus.Delivery;
import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.ModbusTimeoutException;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.serial.Parity;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Several users share one port. */
@Timeout(60)
class SerialLinesTest {

    private static final SerialSettings FAST = SerialSettings.of(115200, Parity.EVEN);
    private static final UnitId ONE = new UnitId(1);
    private static final UnitId TWO = new UnitId(2);

    private final Map<String, FakeBus> ports = new ConcurrentHashMap<>();
    private final SerialLines lines = SerialLines.of(port -> bus(port).channel(),
            builder -> builder.requestTimeout(Duration.ofSeconds(5)));

    private FakeBus bus(String port) {
        return ports.computeIfAbsent(port, p -> new FakeBus());
    }

    private SerialLines.Lease join(String port) {
        return lines.join(port, SerialMode.RTU, FAST);
    }

    @Test
    void theFirstUserOpensThePortAndTheLastOneClosesIt() throws Exception {
        FakeBus bus = bus("a");
        bus.slave(1);
        bus.slave(2);
        SerialLines.Lease first = join("a");
        SerialLines.Lease second = join("a");
        assertThat(bus.opens).hasValue(0);
        assertThat(failure(first.unit(ONE).readHoldingRegisters(0, 1)).delivery()).isEqualTo(Delivery.NOT_SENT);
        get(first.connect());
        get(second.connect());
        get(first.unit(ONE).readHoldingRegisters(0, 1));
        first.close();
        first.close();
        assertThat(failure(first.connect())).isInstanceOf(ModbusConnectionException.class);
        assertThat(failure(first.unit(ONE).readHoldingRegisters(0, 1))).hasMessageContaining("closed")
                .satisfies(e -> assertThat(e.delivery()).isEqualTo(Delivery.NOT_SENT));
        get(second.unit(TWO).readHoldingRegisters(0, 1));
        assertThat(bus.open).hasValue(1);
        second.close();
        assertThat(bus.open).hasValue(0);
        assertThat(bus.opens).hasValue(1);
        assertThat(bus.virtualCalls).isEmpty();
    }

    @Test
    void otherSettingsAreRefusedWhileThePortIsInUse() throws Exception {
        SerialSettings other = SerialSettings.of(9600, Parity.NONE);
        SerialLines.Lease lease = join("a");
        assertThatIllegalStateException().isThrownBy(() -> lines.join("a", SerialMode.RTU, other))
                .withMessageContaining("115200 bit/s 8E1").withMessageContaining("9600 bit/s 8N2");
        assertThatIllegalStateException().isThrownBy(() -> lines.join("a", SerialMode.ASCII, FAST))
                .withMessageContaining("ASCII");
        assertThatIllegalArgumentException().isThrownBy(
                () -> lines.join("b", SerialMode.RTU, new SerialSettings(9600, 7, Parity.EVEN, 1)));
        lease.close();
        lines.join("a", SerialMode.RTU, other).close();
    }

    private static LineOptions.Builder options() {
        return LineOptions.builder();
    }

    private static Duration ms(long millis) {
        return Duration.ofMillis(millis);
    }

    /** The time between two requests to different units: a unit that answered does not make the next one wait. */
    private static Duration timeBetweenRequests(FakeBus bus, SerialLines.Lease lease) throws Exception {
        bus.slave(1);
        bus.slave(2);
        get(lease.connect());
        get(lease.unit(ONE).readHoldingRegisters(0, 1));
        get(lease.unit(TWO).readHoldingRegisters(0, 1));
        int last = bus.requests.size() - 1;
        return Duration.ofNanos(bus.requests.get(last).nanos() - bus.requests.get(last - 1).nanos());
    }

    /** The echo of a write looks like its confirmation: each line must have its own setting. */
    @Test
    @Tag("security")
    void eachPortHasItsOwnEcho() throws Exception {
        bus("echo").echo = true;
        UnitOptions quick = UnitOptions.builder().responseTimeout(ms(300)).build();
        try (SerialLines.Lease echo = lines.join("echo", SerialMode.RTU, FAST, options().localEcho(true).build());
                SerialLines.Lease plain = lines.join("plain", SerialMode.RTU, FAST, LineOptions.DEFAULT)) {
            for (var line : Map.of("echo", echo, "plain", plain).entrySet()) {
                FakeBus bus = bus(line.getKey());
                bus.slave(1);
                get(line.getValue().connect());
                get(line.getValue().unit(ONE).writeSingleRegister(1, 5));
                assertThat(bus.slave(1).holding[1]).isEqualTo(5);
                assertThat(failure(line.getValue().unit(TWO, quick).writeSingleRegister(1, 5)))
                        .isInstanceOf(ModbusTimeoutException.class);
            }
        }
    }

    @Test
    void eachPortHasItsOwnSilence() throws Exception {
        try (SerialLines.Lease slow = lines.join("slow", SerialMode.RTU, FAST,
                options().silenceBeforeRequest(ms(150)).build());
                SerialLines.Lease slower = lines.join("slower", SerialMode.RTU, FAST,
                        options().silenceBeforeRequest(ms(400)).build())) {
            // The lower limit only: a loaded machine can always be slower.
            assertThat(timeBetweenRequests(bus("slow"), slow)).isGreaterThanOrEqualTo(ms(149));
            assertThat(timeBetweenRequests(bus("slower"), slower)).isGreaterThanOrEqualTo(ms(399));
        }
    }

    @Test
    void anOptionReplacesTheValueOfTheSetupAndTheOthersStay() throws Exception {
        bus("a").echo = true;
        bus("b").echo = true;
        try (SerialLines own = SerialLines.of(port -> bus(port).channel(),
                builder -> builder.silenceBeforeRequest(ms(150)).localEcho(true));
                SerialLines.Lease kept = own.join("a", SerialMode.RTU, FAST, options().localEcho(true).build());
                SerialLines.Lease replaced = own.join("b", SerialMode.RTU, FAST,
                        options().silenceBeforeRequest(ms(400)).build())) {
            assertThat(timeBetweenRequests(bus("a"), kept)).isGreaterThanOrEqualTo(ms(149));
            assertThat(timeBetweenRequests(bus("b"), replaced)).isGreaterThanOrEqualTo(ms(399));
            // The echo of the setup is still removed: a write to a slave that is absent does not look good.
            assertThat(failure(replaced.unit(new UnitId(9), UnitOptions.builder().responseTimeout(ms(200)).build())
                    .writeSingleRegister(1, 5))).isInstanceOf(ModbusTimeoutException.class);
        }
    }

    private void assertRefused(String port, SerialMode mode, LineOptions options, String values) {
        assertThatIllegalStateException().isThrownBy(() -> lines.join(port, mode, FAST, options))
                .withMessage("the port " + port + " is in use with " + values);
    }

    @Test
    void anotherOptionIsRefusedAndNamed() throws Exception {
        FakeBus bus = bus("a");
        bus.slave(1);
        LineOptions used = options().silenceBeforeRequest(ms(20)).build();
        SerialLines.Lease first = lines.join("a", SerialMode.RTU, FAST, used);
        get(first.connect());
        assertRefused("a", SerialMode.RTU, options().silenceBeforeRequest(ms(50)).build(),
                "silenceBeforeRequest 20 ms, not 50 ms");
        // Not set is the value of the setup, and for RTU at least the delay of the standard.
        assertRefused("a", SerialMode.RTU, LineOptions.DEFAULT, "silenceBeforeRequest 20 ms, not 1.75 ms");
        assertThatIllegalStateException().isThrownBy(() -> join("a")).withMessageContaining("not 1.75 ms");
        assertRefused("a", SerialMode.RTU, options().silenceBeforeRequest(ms(20)).localEcho(true).build(),
                "localEcho false, not true");
        assertRefused("a", SerialMode.RTU, options().silenceBeforeRequest(ms(20)).frameSilence(ms(70)).build(),
                "frameSilence 50 ms, not 70 ms");
        assertRefused("a", SerialMode.RTU, options().silenceBeforeRequest(ms(50)).turnaroundDelay(ms(0)).build(),
                "turnaroundDelay 100 ms, not 0 ms; silenceBeforeRequest 20 ms, not 50 ms");
        get(first.unit(ONE).readHoldingRegisters(0, 1));
        // The refused users left nothing: the port closes with its only user, and others can come.
        first.close();
        assertThat(bus.open).hasValue(0);
        assertThat(bus.opens).hasValue(1);
        try (SerialLines.Lease next = lines.join("a", SerialMode.RTU, FAST,
                options().silenceBeforeRequest(ms(50)).build())) {
            get(next.connect());
            get(next.unit(ONE).readHoldingRegisters(0, 1));
        }

        lines.join("ascii", SerialMode.ASCII, FAST);
        assertRefused("ascii", SerialMode.ASCII, options().asciiCharacterTimeout(ms(1500)).build(),
                "asciiCharacterTimeout 1000 ms, not 1500 ms");
    }

    /** The values that apply are compared, not the way they were given. */
    @Test
    void theSameValuesAreTheSameLine() {
        LineOptions defaults = options().frameSilence(ms(50)).turnaroundDelay(ms(100)).silenceBeforeRequest(ms(0))
                .localEcho(false).build();
        join("a");
        lines.join("a", SerialMode.RTU, FAST, defaults);
        lines.join("b", SerialMode.RTU, FAST, defaults);
        join("b");
        // Shorter than the delay of the standard, which applies.
        lines.join("b", SerialMode.RTU, FAST, options().silenceBeforeRequest(ms(1)).build());
        // Without effect in the mode.
        lines.join("b", SerialMode.RTU, FAST, options().asciiCharacterTimeout(ms(5)).build());
        lines.join("ascii", SerialMode.ASCII, FAST);
        lines.join("ascii", SerialMode.ASCII, FAST, options().frameSilence(ms(5)).build());
        lines.close();

        try (SerialLines own = SerialLines.of(port -> bus(port).channel(), builder -> builder.localEcho(true))) {
            own.join("a", SerialMode.RTU, FAST);
            own.join("a", SerialMode.RTU, FAST, options().localEcho(true).build());
            own.join("b", SerialMode.RTU, FAST, options().localEcho(false).build());
            assertThatIllegalStateException().isThrownBy(() -> own.join("b", SerialMode.RTU, FAST))
                    .withMessage("the port b is in use with localEcho false, not true");
        }
    }

    /** Applications show this text. */
    @Test
    void otherLineSettingsKeepTheirMessage() {
        lines.join("X", SerialMode.RTU, new SerialSettings(19200, 8, Parity.NONE, 1));
        assertThatIllegalStateException().isThrownBy(() -> lines.join("X", SerialMode.RTU,
                SerialSettings.of(9600, Parity.EVEN), options().localEcho(true).build()))
                .withMessage("the port X is in use with RTU 19200 bit/s 8N1, not RTU 9600 bit/s 8E1");
    }

    /** The user leaves while its request is on the line: the request fails, and nothing keeps the port. */
    @Test
    void aUserThatLeavesDuringItsRequestLeavesNothingBehind() throws Exception {
        FakeBus bus = bus("a");
        bus.slave(1).delayMillis = 1000;
        bus.slave(2);
        SerialLines.Lease leaving = join("a");
        SerialLines.Lease staying = join("a");
        get(leaving.connect());
        var running = leaving.unit(ONE, UnitOptions.builder().readRetries(5).build()).readHoldingRegisters(0, 1);
        TestSupport.await(() -> bus.requests.size() == 1);
        var waiting = leaving.unit(ONE).writeSingleRegister(0, 1);
        var other = staying.unit(TWO).readHoldingRegisters(0, 1);
        leaving.close();
        assertThat(failure(running).delivery()).isEqualTo(Delivery.UNKNOWN);
        assertThat(failure(waiting).delivery()).isEqualTo(Delivery.NOT_SENT);
        get(other);
        assertThat(bus.requests).extracting(FakeBus.Request::unit).containsExactly(1, 2);
        staying.close();
        assertThat(bus.open).hasValue(0);
    }

    /** A port that closes slowly is open once at a time, also when the next user comes at once. */
    @Test
    void theNextUserWaitsForTheCloseOfThePort() throws Exception {
        FakeBus bus = bus("a");
        bus.slave(1);
        bus.closeMillis = 300;
        SerialLines.Lease before = join("a");
        get(before.connect());
        Thread closing = Thread.ofPlatform().start(before::close);
        TestSupport.await(() -> bus.calls.contains("close"));
        try (SerialLines.Lease after = join("a")) {
            get(after.connect());
            get(after.unit(ONE).readHoldingRegisters(0, 1));
        }
        closing.join();
        assertThat(bus.opens).hasValue(2);
        assertThat(bus.mostOpen).hasValue(1);
    }

    @Test
    void aPortThatDoesNotOpenOpensForALaterRequest() throws Exception {
        FakeBus bus = bus("a");
        bus.slave(1);
        bus.failOpen = true;
        try (SerialLines.Lease lease = join("a")) {
            failure(lease.connect());
            bus.failOpen = false;
            get(lease.unit(ONE).readHoldingRegisters(0, 1));
        }
    }

    @Test
    void theNumberOfPortsIsBoundedAndCloseEndsAll() throws Exception {
        for (int i = 0; i < SerialLines.MAX_PORTS; i++) {
            join("p" + i);
        }
        assertThatIllegalStateException().isThrownBy(() -> join("one more")).withMessageContaining("256");
        SerialLines.Lease again = join("p0");
        get(again.connect());
        lines.close();
        lines.close();
        assertThat(bus("p0").open).hasValue(0);
        assertThatIllegalStateException().isThrownBy(() -> join("p0"));
        assertThat(failure(again.connect())).hasMessageContaining("closed");
    }
}
