package com.monindo.protocol.modbus.client;

import static com.monindo.protocol.modbus.client.TestSupport.failure;
import static com.monindo.protocol.modbus.client.TestSupport.get;
import static com.monindo.protocol.modbus.client.TestSupport.on;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.monindo.protocol.modbus.Delivery;
import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.ModbusException;
import com.monindo.protocol.modbus.ModbusExceptionResponse;
import com.monindo.protocol.modbus.ModbusTimeoutException;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.WordOrder;
import com.monindo.protocol.modbus.points.Point;
import com.monindo.protocol.modbus.points.PointValue;
import com.monindo.protocol.modbus.points.PointValueException;
import com.monindo.protocol.modbus.points.ValueType;
import java.math.BigDecimal;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** One write, then one read of the same items, with nothing in between. */
@Timeout(60)
@Tag("security")
class WriteVerifiedTest {

    private static final UnitId UNIT = new UnitId(1);
    private static final UnitOptions MASK = UnitOptions.builder().maskWrite(true).build();
    private static final Point REGISTER = Point.holdingRegister("r", 5).build();

    private FakeDevice device;
    private ModbusClient client;

    @BeforeEach
    void start() throws Exception {
        device = new FakeDevice();
        client = ModbusClient.tcp("127.0.0.1", device.port()).requestTimeout(Duration.ofSeconds(2)).build();
        get(client.connect());
    }

    @AfterEach
    void stop() throws Exception {
        client.close();
        device.close();
    }

    @Test
    void eachKindOfPointIsWrittenAndReadBack() throws Exception {
        ModbusUnit unit = client.unit(UNIT, MASK);
        Point scaled = Point.holdingRegister("s", 10).type(ValueType.INT32).wordOrder(WordOrder.CDAB)
                .scale(new BigDecimal("0.1")).build();
        assertThat(get(unit.writeVerified(scaled, PointValue.of(new BigDecimal("-21.5")))))
                .isEqualTo(PointValue.of(new BigDecimal("-21.5")));
        assertThat(get(unit.writeVerified(Point.coil("c", 3).build(), PointValue.of(true))))
                .isEqualTo(PointValue.of(true));
        assertThat(get(unit.writeVerified(REGISTER, PointValue.of(7)))).isEqualTo(PointValue.of(7));
        Point other = Point.holdingRegister("o", 6).unit(new UnitId(9)).build();
        get(unit.writeVerified(other, PointValue.of(1)));
        assertThat(device.log).containsExactly("16:10+2", "3:10+2", "5:3", "1:3+1", "6:5", "3:5+1", "6:6", "3:6+1");
        assertThat(device.units).containsExactly(1, 1, 1, 1, 1, 1, 9, 9);
        assertThat(client.statistics().requests()).isEqualTo(8);
        assertThat(client.statistics().successes()).isEqualTo(8);
    }

    /** The device gets the bits of the double, also when its decimal has 17 digits. */
    @Test
    void aDoubleIsWrittenWithoutAChange() throws Exception {
        double value = 0.30000000000000004;
        Point point = Point.holdingRegister("d", 10).type(ValueType.FLOAT64).wordOrder(WordOrder.ABCD).build();
        PointValue written = PointValue.of(BigDecimal.valueOf(value));
        assertThat(get(client.unit(UNIT).writeVerified(point, written))).isEqualTo(written);
        long bits = Double.doubleToRawLongBits(value);
        for (int i = 0; i < 4; i++) {
            assertThat(device.holding[10 + i]).isEqualTo((int) (bits >>> 48 - 16 * i & 0xFFFF));
        }
    }

    /** One bit: function 22 on the line order of the register, and the other bits do not matter. */
    @Test
    void oneBitOfARegister() throws Exception {
        ModbusUnit unit = client.unit(UNIT, MASK);
        for (WordOrder order : WordOrder.values()) {
            boolean swapped = order == WordOrder.BADC || order == WordOrder.DCBA;
            Point bit = Point.holdingRegister("b", 20).bit(3).wordOrder(order).build();
            device.holding[20] = 0x4040;
            assertThat(get(unit.writeVerified(bit, PointValue.of(true)))).isEqualTo(PointValue.of(true));
            assertThat(device.holding[20]).isEqualTo(swapped ? 0x4840 : 0x4048);
            get(unit.write(bit, PointValue.of(false)));
            assertThat(device.holding[20]).isEqualTo(0x4040);
        }
        assertThat(device.log).startsWith("22:20", "3:20+1", "22:20").noneMatch(l -> l.startsWith("6:"));
        device.ignoreWrites = true;
        Point bit = Point.holdingRegister("b", 20).bit(3).build();
        WriteNotVerifiedException failure = (WriteNotVerifiedException) failure(
                unit.writeVerified(bit, PointValue.of(true)));
        assertThat(failure.writtenRegisters()).isEmpty();
        assertThat(failure.readBackRegisters()).contains(RegisterValues.of(0x4040));
        assertThat(failure.readBack()).contains(PointValue.of(false));
    }

    private static PointValueException.Reason refusal(ModbusUnit unit, Point point, PointValue value) {
        PointValueException.Reason reason = catchThrowableOfType(PointValueException.class,
                () -> unit.writeVerified(point, value)).reason();
        assertThat(catchThrowableOfType(PointValueException.class, () -> unit.write(point, value)).reason())
                .isEqualTo(reason);
        return reason;
    }

    @Test
    void whatCannotBeWrittenIsRefusedBeforeItIsSent() {
        ModbusUnit unit = client.unit(UNIT);
        Point bit = Point.holdingRegister("b", 20).bit(3).build();
        Point whole = Point.holdingRegister("w", 20).type(ValueType.BOOL).build();
        PointValueException.Reason notWritable = PointValueException.Reason.NOT_WRITABLE;
        assertThat(refusal(unit, bit, PointValue.of(true))).isEqualTo(notWritable);
        assertThat(refusal(client.unit(UNIT, MASK), whole, PointValue.of(true))).isEqualTo(notWritable);
        assertThat(refusal(unit, Point.inputRegister("i", 1).build(), PointValue.of(1))).isEqualTo(notWritable);
        assertThat(refusal(unit, bit, PointValue.of(1))).isEqualTo(PointValueException.Reason.WRONG_KIND);
        assertThat(refusal(unit, REGISTER, PointValue.of(-1))).isEqualTo(PointValueException.Reason.OUT_OF_RANGE);
        org.assertj.core.api.Assertions.assertThatNullPointerException().isThrownBy(() -> unit.write(REGISTER, null));
        assertThat(device.log).isEmpty();
        try (ModbusClient serial = on(new FakeBus()).build()) {
            assertThatIllegalArgumentException().isThrownBy(
                    () -> serial.unit(UnitId.BROADCAST).writeVerified(REGISTER, PointValue.of(1)));
            assertThatIllegalArgumentException().isThrownBy(
                    () -> serial.unit(new UnitId(250)).writeVerified(REGISTER, PointValue.of(1)));
        }
    }

    @Test
    void anotherValueIsAFailureWithBoth() {
        device.ignoreWrites = true;
        device.holding[5] = 40;
        WriteNotVerifiedException failure = (WriteNotVerifiedException) failure(
                client.unit(UNIT).writeVerified(REGISTER, PointValue.of(41)));
        assertThat(failure.delivery()).isEqualTo(Delivery.ANSWERED);
        assertThat(failure.written()).isEqualTo(PointValue.of(41));
        assertThat(failure.readBack()).contains(PointValue.of(40));
        assertThat(failure.writtenRegisters()).contains(RegisterValues.of(41));
        assertThat(failure.readBackRegisters()).contains(RegisterValues.of(40));
        assertThat(device.log).containsExactly("6:5", "3:5+1");
    }

    /** The registers are compared, not the values: 0.0 and -0.0 are equal numbers and other registers. */
    @Test
    void theComparisonIsOnTheRegisters() {
        device.ignoreWrites = true;
        device.holding[30] = 0x8000;
        Point number = Point.holdingRegister("f", 30).type(ValueType.FLOAT32).wordOrder(WordOrder.ABCD).build();
        WriteNotVerifiedException failure = (WriteNotVerifiedException) failure(
                client.unit(UNIT).writeVerified(number, PointValue.of(0)));
        assertThat(failure.readBackRegisters()).contains(RegisterValues.of(0x8000, 0));
    }

    /** The write is confirmed and the read is not: the write is not sent again, whatever the retries. */
    @Test
    void aReadBackThatFailsSaysThatTheWriteWasConfirmed() throws Exception {
        device.missing = 5;
        ModbusUnit unit = client.unit(UNIT, UnitOptions.builder().readRetries(3).build());
        WriteNotVerifiedException refused = (WriteNotVerifiedException) failure(
                unit.writeVerified(REGISTER, PointValue.of(8)));
        assertThat(refused.readBack()).isEmpty();
        assertThat(refused.readBackRegisters()).isEmpty();
        assertThat(refused).hasCauseInstanceOf(ModbusExceptionResponse.class).hasMessageContaining("confirmed");
        assertThat(device.log).containsExactly("6:5", "3:5+1");
        assertThat(device.holding[5]).isEqualTo(8);
        try (ScriptedServer server = new ScriptedServer(); ModbusClient slow = ModbusClient.tcp("127.0.0.1",
                server.port()).requestTimeout(Duration.ofMillis(300)).readRetries(3).build()) {
            get(slow.connect());
            var stage = slow.unit(UNIT).writeVerified(REGISTER, PointValue.of(8));
            server.next().reply("0600050008");
            assertThat(server.next().pdu()).startsWith("03");
            assertThat(failure(stage)).isInstanceOf(WriteNotVerifiedException.class).cause()
                    .isInstanceOf(ModbusTimeoutException.class)
                    .satisfies(e -> assertThat(((ModbusException) e).delivery()).isEqualTo(Delivery.UNKNOWN));
            assertThat(server.silent()).isTrue();
        }
    }

    @Test
    void aWriteThatFailsIsNotReadBack() throws Exception {
        device.exception = 4;
        assertThat(failure(client.unit(UNIT).writeVerified(REGISTER, PointValue.of(8))))
                .isInstanceOf(ModbusExceptionResponse.class);
        assertThat(device.log).containsExactly("6:5");
        try (ScriptedServer server = new ScriptedServer(); ModbusClient lost = ModbusClient.tcp("127.0.0.1",
                server.port()).build()) {
            get(lost.connect());
            var stage = lost.unit(UNIT).writeVerified(REGISTER, PointValue.of(8));
            server.next().hangUp();
            assertThat(failure(stage)).isInstanceOf(ModbusConnectionException.class)
                    .satisfies(e -> assertThat(e.delivery()).isEqualTo(Delivery.UNKNOWN));
        }
    }

    /** Also with several requests in flight, no request of the client goes between the write and its read-back. */
    @Test
    void nothingGoesBetweenTheTwo() throws Exception {
        try (ScriptedServer server = new ScriptedServer(); ModbusClient busy = ModbusClient.tcp("127.0.0.1",
                server.port()).maxInFlight(16).build()) {
            get(busy.connect());
            for (int round = 0; round < 20; round++) {
                var before = busy.readInputRegisters(UNIT, 0, 1);
                var verified = busy.unit(UNIT).writeVerified(REGISTER, PointValue.of(8));
                var after = busy.readInputRegisters(UNIT, 1, 1);
                server.next().reply("04020000");
                ScriptedServer.Received write = server.next();
                assertThat(write.pdu()).isEqualTo("0600050008");
                if (round == 0) {
                    assertThat(server.silent()).isTrue();
                }
                write.reply("0600050008");
                ScriptedServer.Received read = server.next();
                assertThat(read.pdu()).isEqualTo("0300050001");
                server.next().reply("04020000");
                read.reply("03020008");
                get(before);
                get(verified);
                get(after);
            }
        }
    }

    @Test
    void aCancelOrACloseBetweenTheTwoLeavesNothingBehind() throws Exception {
        try (ScriptedServer server = new ScriptedServer()) {
            ModbusClient one = ModbusClient.tcp("127.0.0.1", server.port()).maxPendingRequests(1).build();
            get(one.connect());
            var cancelled = one.unit(UNIT).writeVerified(REGISTER, PointValue.of(8)).toCompletableFuture();
            server.next().reply("0600050008");
            server.next();
            cancelled.cancel(false);
            var next = one.unit(UNIT).writeVerified(REGISTER, PointValue.of(9));
            server.next().reply("0600050009");
            server.next();
            one.close();
            assertThat(failure(next)).isInstanceOf(WriteNotVerifiedException.class)
                    .hasCauseInstanceOf(ModbusConnectionException.class);
        }
    }

    @Test
    void onASerialLineToo() throws Exception {
        FakeBus bus = new FakeBus();
        bus.slave(1).delayMillis = 20;
        bus.slave(2);
        try (ModbusClient line = on(bus).build()) {
            get(line.connect());
            var verified = line.unit(UNIT).writeVerified(REGISTER, PointValue.of(8));
            var other = line.readHoldingRegisters(new UnitId(2), 0, 1);
            assertThat(get(verified)).isEqualTo(PointValue.of(8));
            get(other);
            assertThat(bus.requests).extracting(FakeBus.Request::unit).containsExactly(1, 1, 2);
        }
    }
}
