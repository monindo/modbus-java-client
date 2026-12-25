package com.monindo.protocol.modbus.client.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.monindo.protocol.modbus.Delivery;
import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.ModbusException;
import com.monindo.protocol.modbus.ModbusTimeoutException;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.WordOrder;
import com.monindo.protocol.modbus.client.FakeBus;
import com.monindo.protocol.modbus.client.FakeDevice;
import com.monindo.protocol.modbus.client.LineOptions;
import com.monindo.protocol.modbus.client.ModbusClient;
import com.monindo.protocol.modbus.client.ModbusUnit;
import com.monindo.protocol.modbus.client.SerialLines;
import com.monindo.protocol.modbus.client.UnitOptions;
import com.monindo.protocol.modbus.client.WriteNotVerifiedException;
import com.monindo.protocol.modbus.client.poll.ReadPlan;
import com.monindo.protocol.modbus.client.poll.Sample;
import com.monindo.protocol.modbus.points.Point;
import com.monindo.protocol.modbus.points.PointValue;
import com.monindo.protocol.modbus.points.ValueType;
import com.monindo.protocol.modbus.serial.Parity;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * An application that reads and writes named values of devices, on TCP and on a shared serial line. It uses the public
 * API only, and it has no code of its own for the types, the merge of reads, the read-back, the reconnection or the
 * share of a port.
 */
@Timeout(60)
class ThinApplicationTest {

    private static final UnitId ONE = new UnitId(1);
    private static final UnitId TWO = new UnitId(2);
    private static final UnitOptions WITH_BITS = UnitOptions.builder().maskWrite(true).build();

    private static final Point ENERGY = Point.holdingRegister("energy", 10).type(ValueType.UINT64)
            .wordOrder(WordOrder.CDAB).scale(new BigDecimal("0.001")).build();
    private static final Point SETPOINT = Point.holdingRegister("setpoint", 14).type(ValueType.FLOAT32)
            .wordOrder(WordOrder.DCBA).build();
    private static final Point ENABLE = Point.holdingRegister("enable", 16).bit(9).build();
    private static final Point PUMP = Point.coil("pump", 3).build();

    /** The one gateway of the application. It does not know which line the unit is on. */
    private static void readsAndWrites(ModbusUnit unit) {
        for (var write : List.of(java.util.Map.entry(ENERGY, PointValue.of(new BigDecimal("18446744073709551.615"))),
                java.util.Map.entry(SETPOINT, PointValue.of(new BigDecimal("21.5"))),
                java.util.Map.entry(ENABLE, PointValue.of(true)), java.util.Map.entry(PUMP, PointValue.of(true)))) {
            assertThat(ModbusClient.await(unit.writeVerified(write.getKey(), write.getValue())))
                    .isEqualTo(write.getValue());
        }
        List<Sample> samples = ModbusClient.await(unit.read(ReadPlan.of(List.of(ENERGY, SETPOINT, ENABLE, PUMP))));
        assertThat(samples).extracting(s -> s.value().orElseThrow()).containsExactly(
                PointValue.of(new BigDecimal("18446744073709551.615")), PointValue.of(new BigDecimal("21.5")),
                PointValue.of(true), PointValue.of(true));
        assertThat(samples.stream().map(s -> s.request().orElseThrow()).distinct()).hasSize(2);
    }

    @Test
    void oneGatewayServesTcpAndSerial() throws Exception {
        FakeBus bus = new FakeBus();
        bus.slave(1);
        try (FakeDevice device = new FakeDevice();
                ModbusClient tcp = ModbusClient.tcp("127.0.0.1", device.port()).build();
                SerialLines lines = SerialLines.of(port -> bus.channel());
                SerialLines.Lease lease = lines.join("a", SerialMode.RTU, SerialSettings.of(115200, Parity.EVEN))) {
            ModbusClient.await(tcp.connect());
            ModbusClient.await(lease.connect());
            readsAndWrites(tcp.unit(ONE, WITH_BITS));
            readsAndWrites(lease.unit(ONE, WITH_BITS));
        }
    }

    /** What to tell a person after a write: each case has its own type or value. */
    @Test
    void theResultOfAWriteIsClear() throws Exception {
        try (FakeDevice device = new FakeDevice();
                ModbusClient client = ModbusClient.tcp("127.0.0.1", device.port()).build()) {
            ModbusClient.await(client.connect());
            device.ignoreWrites = true;
            assertThatExceptionOfType(WriteNotVerifiedException.class).isThrownBy(
                    () -> ModbusClient.await(client.unit(ONE).writeVerified(SETPOINT, PointValue.of(5))))
                    .satisfies(e -> assertThat(e.readBack()).contains(PointValue.of(new BigDecimal("0.0"))));
            client.close();
            assertThatExceptionOfType(ModbusException.class).isThrownBy(
                    () -> ModbusClient.await(client.unit(ONE).writeVerified(SETPOINT, PointValue.of(5))))
                    .satisfies(e -> assertThat(e.delivery()).isEqualTo(Delivery.NOT_SENT));
        }
    }

    @Test
    void aDeadDeviceCostsOneTimeOutInACycle() throws Exception {
        FakeBus bus = new FakeBus();
        bus.slave(1).silent = true;
        bus.slave(2);
        List<Point> scattered = java.util.stream.IntStream.range(0, 20)
                .mapToObj(i -> Point.holdingRegister("p" + i, i * 5).build()).toList();
        try (SerialLines lines = SerialLines.of(port -> bus.channel(),
                builder -> builder.responseTimeout(Duration.ofMillis(200)));
                SerialLines.Lease lease = lines.join("a", SerialMode.RTU, SerialSettings.of(115200, Parity.EVEN))) {
            ModbusClient.await(lease.connect());
            List<Sample> dead = ModbusClient.await(lease.unit(ONE).read(ReadPlan.of(scattered)));
            assertThat(dead).allMatch(s -> s.failure().isPresent()).filteredOn(Sample::attempted).hasSize(1);
            assertThat(ModbusClient.await(lease.unit(TWO).read(ReadPlan.of(scattered))))
                    .allMatch(s -> s.value().isPresent());
            assertThat(bus.requests).hasSize(21);
        }
    }

    /** The application gives its address rule, and the client does the rest when the connection is lost. */
    @Test
    void theClientReconnectsWithTheAddressRuleOfTheApplication() throws Exception {
        AtomicInteger asked = new AtomicInteger();
        try (FakeDevice device = new FakeDevice(); ModbusClient client = ModbusClient.tcp("plc", device.port())
                .reconnectDelay(Duration.ofMillis(10)).reconnectJitter(0.5).addressResolver(host -> {
                    if (asked.incrementAndGet() == 1) {
                        throw new IOException("not permitted");
                    }
                    return InetAddress.getLoopbackAddress();
                }).build()) {
            assertThatExceptionOfType(ModbusConnectionException.class).isThrownBy(
                    () -> ModbusClient.await(client.connect())).havingRootCause().withMessage("not permitted");
            // Requests fail at once until the delay is over.
            Thread.sleep(50);
            ModbusClient.await(client.readHoldingRegisters(ONE, 0, 1));
            device.drop();
            while (client.isConnected()) {
                Thread.sleep(5);
            }
            ModbusClient.await(client.readHoldingRegisters(ONE, 0, 1));
            assertThat(asked).hasValue(3);
        }
    }

    /** Two lines with other adapters: the application gives the options of each line, and keeps nothing itself. */
    @Test
    void twoLinesThatDiffer() throws Exception {
        FakeBus withEcho = new FakeBus();
        withEcho.echo = true;
        withEcho.slave(1);
        FakeBus slow = new FakeBus();
        slow.slave(1);
        SerialSettings settings = SerialSettings.of(115200, Parity.EVEN);
        LineOptions echo = LineOptions.builder().localEcho(true).build();
        LineOptions silence = LineOptions.builder().silenceBeforeRequest(Duration.ofMillis(50)).build();
        try (SerialLines lines = SerialLines.of(port -> port.equals("a") ? withEcho.channel() : slow.channel(),
                builder -> builder.responseTimeout(Duration.ofMillis(300)));
                SerialLines.Lease first = lines.join("a", SerialMode.RTU, settings, echo);
                SerialLines.Lease second = lines.join("b", SerialMode.RTU, settings, silence)) {
            for (SerialLines.Lease lease : List.of(first, second)) {
                ModbusClient.await(lease.connect());
                readsAndWrites(lease.unit(ONE, WITH_BITS));
                assertThatExceptionOfType(ModbusTimeoutException.class).isThrownBy(
                        () -> ModbusClient.await(lease.unit(TWO).writeSingleRegister(0, 1)));
            }
            for (int i = 1; i < slow.requests.size(); i++) {
                assertThat(slow.requests.get(i).nanos() - slow.requests.get(i - 1).nanos())
                        .isGreaterThanOrEqualTo(Duration.ofMillis(49).toNanos());
            }
            assertThatIllegalStateException().isThrownBy(
                    () -> lines.join("a", SerialMode.RTU, settings, silence)).withMessageContaining("localEcho");
        }
    }

    /** Two devices of the application share a port: one open, one close, and the same settings for both. */
    @Test
    void twoDevicesShareOnePort() throws Exception {
        FakeBus bus = new FakeBus();
        bus.slave(1);
        bus.slave(2);
        SerialSettings settings = SerialSettings.of(115200, Parity.EVEN);
        try (SerialLines lines = SerialLines.of(port -> bus.channel())) {
            SerialLines.Lease first = lines.join("a", SerialMode.RTU, settings);
            SerialLines.Lease second = lines.join("a", SerialMode.RTU, settings);
            ModbusClient.await(first.connect());
            ModbusClient.await(second.connect());
            assertThatIllegalStateException().isThrownBy(
                    () -> lines.join("a", SerialMode.RTU, SerialSettings.of(9600, Parity.NONE)));
            readsAndWrites(first.unit(ONE, WITH_BITS));
            first.close();
            readsAndWrites(second.unit(TWO, WITH_BITS));
            assertThat(bus.opens).hasValue(1);
            second.close();
            assertThat(bus.open).hasValue(0);
        }
    }
}
