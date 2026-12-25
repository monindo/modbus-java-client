package com.monindo.protocol.modbus.client;

import static com.monindo.protocol.modbus.client.RegisterWrites.BOTH;
import static com.monindo.protocol.modbus.client.RegisterWrites.MULTIPLE_ONLY;
import static com.monindo.protocol.modbus.client.RegisterWrites.SINGLE_ONLY;
import static com.monindo.protocol.modbus.client.TestSupport.failure;
import static com.monindo.protocol.modbus.client.TestSupport.get;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.monindo.protocol.modbus.ExceptionCode;
import com.monindo.protocol.modbus.ModbusExceptionResponse;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.WordOrder;
import com.monindo.protocol.modbus.points.Point;
import com.monindo.protocol.modbus.points.PointValue;
import com.monindo.protocol.modbus.points.PointValueException;
import com.monindo.protocol.modbus.points.ValueType;
import com.monindo.protocol.modbus.serial.Parity;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The function that writes the registers of a point, for a device that has 06, 16 or both. */
@Timeout(60)
@Tag("security")
class RegisterWritesTest {

    private static final UnitId ONE = new UnitId(1);
    private static final UnitId TWO = new UnitId(2);
    private static final PointValue VALUE = PointValue.of(new BigDecimal("21.5"));
    private static final Point SHORT = Point.holdingRegister("short", 5).scale(new BigDecimal("0.1")).build();
    private static final Point FLOAT = Point.holdingRegister("float", 10).type(ValueType.FLOAT32)
            .wordOrder(WordOrder.ABCD).build();
    private static final Point DOUBLE = Point.holdingRegister("double", 20).type(ValueType.FLOAT64)
            .wordOrder(WordOrder.ABCD).build();

    private FakeDevice device;

    @BeforeEach
    void start() throws Exception {
        device = new FakeDevice();
    }

    @AfterEach
    void stop() throws Exception {
        device.close();
    }

    private ModbusClient client(RegisterWrites functions) throws Exception {
        ModbusClient client = ModbusClient.tcp("127.0.0.1", device.port()).registerWrites(functions).build();
        get(client.connect());
        return client;
    }

    private static UnitOptions only(RegisterWrites functions) {
        return UnitOptions.builder().registerWrites(functions).build();
    }

    private static void refused(ModbusUnit unit, Point point) {
        for (Runnable write : List.<Runnable>of(() -> unit.write(point, VALUE), () -> unit.writeVerified(point, VALUE))) {
            PointValueException e = catchThrowableOfType(PointValueException.class, write::run);
            assertThat(e.reason()).isEqualTo(PointValueException.Reason.NOT_WRITABLE);
            assertThat(e).hasMessage("a value of " + point.length() + " registers needs function 16, and "
                    + "registerWrites(SINGLE_ONLY) says that the device does not have it");
        }
    }

    @ParameterizedTest
    @EnumSource(RegisterWrites.class)
    void theFunctionOnTheLine(RegisterWrites functions) throws Exception {
        try (ModbusClient client = client(functions)) {
            ModbusUnit unit = client.unit(ONE);
            get(unit.write(SHORT, VALUE));
            assertThat(get(unit.writeVerified(SHORT, VALUE))).isEqualTo(VALUE);
            String one = functions == MULTIPLE_ONLY ? "16:5+1" : "6:5";
            assertThat(device.log).containsExactly(one, one, "3:5+1");
            assertThat(device.holding[5]).isEqualTo(215);
            device.log.clear();
            if (functions == SINGLE_ONLY) {
                refused(unit, FLOAT);
                refused(unit, DOUBLE);
                assertThat(device.log).isEmpty();
                assertThat(client.statistics().requests()).isEqualTo(3);
            } else {
                for (Point point : List.of(FLOAT, DOUBLE)) {
                    get(unit.write(point, VALUE));
                    assertThat(get(unit.writeVerified(point, VALUE))).isEqualTo(VALUE);
                }
                assertThat(device.log).containsExactly("16:10+2", "16:10+2", "3:10+2", "16:20+4", "16:20+4", "3:20+4");
            }
        }
    }

    @Test
    void theDefaultIsBoth() throws Exception {
        try (ModbusClient client = ModbusClient.tcp("127.0.0.1", device.port()).build()) {
            get(client.connect());
            get(client.unit(ONE).write(SHORT, VALUE));
            get(client.unit(ONE).write(FLOAT, VALUE));
            assertThat(device.log).containsExactly("6:5", "16:10+2");
        }
    }

    /** Function, address, quantity of registers, byte count, value; the answer has the address and the quantity. */
    @Test
    void theBytesOfOneRegisterWithFunction16() throws Exception {
        try (ScriptedServer server = new ScriptedServer(); ModbusClient client = ModbusClient.tcp("127.0.0.1",
                server.port()).registerWrites(MULTIPLE_ONLY).build()) {
            get(client.connect());
            var write = client.unit(ONE).write(SHORT, VALUE);
            ScriptedServer.Received request = server.next();
            assertThat(request.pdu()).isEqualTo("10" + "0005" + "0001" + "02" + "00d7");
            request.reply("1000050001");
            get(write);
            assertThat(server.silent()).isTrue();
        }
    }

    @Test
    void theUnitWinsOverTheClient() throws Exception {
        try (ModbusClient client = client(MULTIPLE_ONLY)) {
            get(client.unit(ONE).write(SHORT, VALUE));
            get(client.unit(ONE, UnitOptions.builder().readRetries(1).build()).write(SHORT, VALUE));
            get(client.unit(ONE, only(SINGLE_ONLY)).write(SHORT, VALUE));
            get(client.unit(TWO, only(BOTH)).write(SHORT, VALUE));
            refused(client.unit(ONE, only(SINGLE_ONLY)), FLOAT);
            // A point that names another unit is written with the settings of the view.
            Point other = Point.holdingRegister("other", 6).unit(TWO).build();
            get(client.unit(ONE).write(other, PointValue.of(1)));
            assertThat(device.log).containsExactly("16:5+1", "16:5+1", "6:5", "6:5", "16:6+1");
            assertThat(device.units).containsExactly(1, 1, 1, 2, 2);
        }
        device.log.clear();
        try (ModbusClient client = client(BOTH)) {
            get(client.unit(ONE, only(MULTIPLE_ONLY)).write(SHORT, VALUE));
            get(client.unit(TWO, only(SINGLE_ONLY)).write(SHORT, VALUE));
            get(client.unit(TWO).write(FLOAT, VALUE));
            assertThat(device.log).containsExactly("16:5+1", "6:5", "16:10+2");
        }
    }

    @Test
    void onASharedSerialLineToo() throws Exception {
        FakeBus bus = new FakeBus();
        bus.slave(1).absent.add(6);
        bus.slave(2).absent.add(16);
        try (SerialLines lines = SerialLines.of(port -> bus.channel());
                SerialLines.Lease lease = lines.join("a", SerialMode.RTU, SerialSettings.of(115200, Parity.EVEN))) {
            get(lease.connect());
            assertThat(get(lease.unit(ONE, only(MULTIPLE_ONLY)).writeVerified(SHORT, VALUE))).isEqualTo(VALUE);
            assertThat(get(lease.unit(TWO, only(SINGLE_ONLY)).writeVerified(SHORT, VALUE))).isEqualTo(VALUE);
            refused(lease.unit(TWO, only(SINGLE_ONLY)), FLOAT);
            assertThat(bus.requests).extracting(FakeBus.Request::function).containsExactly(16, 3, 6, 3);
        }
    }

    @Test
    void theMethodsWithTheNameOfAFunctionSendIt() throws Exception {
        for (RegisterWrites functions : RegisterWrites.values()) {
            device.log.clear();
            try (ModbusClient client = client(functions)) {
                get(client.writeSingleRegister(ONE, 1, 7));
                get(client.writeMultipleRegisters(ONE, 1, RegisterValues.of(7)));
                ModbusUnit unit = client.unit(ONE, only(functions));
                get(unit.writeSingleRegister(1, 7));
                get(unit.writeMultipleRegisters(1, RegisterValues.of(7, 8)));
                get(unit.write(Point.coil("coil", 3).build(), PointValue.of(true)));
                assertThat(device.log).containsExactly("6:1", "16:1+1", "6:1", "16:1+2", "5:3");
            }
        }
        try (ScriptedServer server = new ScriptedServer(); ModbusClient client = ModbusClient.tcp("127.0.0.1",
                server.port()).registerWrites(SINGLE_ONLY).build()) {
            get(client.connect());
            var both = client.unit(ONE).readWriteMultipleRegisters(0, 1, 1, RegisterValues.of(7, 8));
            ScriptedServer.Received request = server.next();
            assertThat(request.pdu()).startsWith("17");
            request.reply("17020001");
            get(both);
        }
    }

    /** One request, and the exception goes to the caller: the client does not try the other function. */
    private void exceptionOne(ModbusUnit unit, Point point, int function) {
        device.log.clear();
        assertThat(failure(unit.writeVerified(point, VALUE))).isInstanceOfSatisfying(ModbusExceptionResponse.class, e -> {
            assertThat(e.exceptionCode()).isEqualTo(ExceptionCode.ILLEGAL_FUNCTION);
            assertThat(e).hasMessage("Exception 1 (IllegalFunction) to function " + function);
        });
        assertThat(device.log).singleElement().asString().startsWith(function + ":");
    }

    @Test
    void aDeviceWithFunction16Only() throws Exception {
        device.absent.add(6);
        try (ModbusClient client = client(BOTH)) {
            exceptionOne(client.unit(ONE), SHORT, 6);
            exceptionOne(client.unit(ONE, only(SINGLE_ONLY)), SHORT, 6);
            ModbusUnit right = client.unit(ONE, only(MULTIPLE_ONLY));
            assertThat(get(right.writeVerified(SHORT, VALUE))).isEqualTo(VALUE);
            assertThat(get(right.writeVerified(FLOAT, VALUE))).isEqualTo(VALUE);
        }
    }

    @Test
    void aDeviceWithFunction06Only() throws Exception {
        device.absent.add(16);
        try (ModbusClient client = client(BOTH)) {
            exceptionOne(client.unit(ONE), FLOAT, 16);
            exceptionOne(client.unit(ONE, only(MULTIPLE_ONLY)), SHORT, 16);
            ModbusUnit right = client.unit(ONE, only(SINGLE_ONLY));
            assertThat(get(right.writeVerified(SHORT, VALUE))).isEqualTo(VALUE);
            device.log.clear();
            refused(right, FLOAT);
            assertThat(device.log).isEmpty();
        }
    }
}
