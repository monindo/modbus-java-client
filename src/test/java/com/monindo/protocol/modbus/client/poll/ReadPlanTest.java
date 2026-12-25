package com.monindo.protocol.modbus.client.poll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.monindo.protocol.modbus.Delivery;
import com.monindo.protocol.modbus.ExceptionCode;
import com.monindo.protocol.modbus.FunctionCode;
import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.ModbusExceptionResponse;
import com.monindo.protocol.modbus.ModbusProtocolException;
import com.monindo.protocol.modbus.ModbusTimeoutException;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.WordOrder;
import com.monindo.protocol.modbus.client.FakeDevice;
import com.monindo.protocol.modbus.client.ModbusClient;
import com.monindo.protocol.modbus.client.ModbusUnit;
import com.monindo.protocol.modbus.points.Point;
import com.monindo.protocol.modbus.points.PointValue;
import com.monindo.protocol.modbus.points.ValueType;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import com.monindo.protocol.modbus.support.PipeChannel;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class ReadPlanTest {

    private static final UnitId UNIT = new UnitId(1);

    private FakeDevice device;
    private ModbusClient client;
    private ModbusUnit unit;

    @BeforeEach
    void start() throws Exception {
        device = new FakeDevice();
        client = ModbusClient.tcp("127.0.0.1", device.port()).requestTimeout(Duration.ofMillis(400)).build();
        get(client.connect());
        unit = client.unit(UNIT);
    }

    @AfterEach
    void stop() throws Exception {
        client.close();
        device.close();
    }

    private static <T> T get(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(20, TimeUnit.SECONDS);
    }

    private static Point hr(String name, int address) {
        return Point.holdingRegister(name, address).build();
    }

    @Test
    void theResultsHaveTheOrderOfThePointsAndTellTheirRequest() throws Exception {
        device.holding[1] = 0x1170;
        device.holding[2] = 1;
        device.holding[3] = 9;
        device.bits[4] = true;
        Point last = hr("last", 3);
        Point wide = Point.holdingRegister("wide", 1).type(ValueType.UINT32).wordOrder(WordOrder.CDAB).build();
        Point coil = Point.coil("coil", 4).build();
        Point flag = Point.holdingRegister("flag", 3).bit(3).build();
        ReadPlan plan = ReadPlan.of(List.of(last, coil, wide, flag));
        assertThat(plan.points()).containsExactly(last, coil, wide, flag);
        List<String> arrived = new ArrayList<>();
        List<Sample> samples = get(unit.read(plan, s -> arrived.add(s.point().name())));
        assertThat(samples).extracting(Sample::point).containsExactly(last, coil, wide, flag);
        assertThat(arrived).containsExactly("wide", "last", "flag", "coil");
        assertThat(samples).allMatch(Sample::attempted);
        assertThat(samples).extracting(s -> s.value().orElseThrow()).containsExactly(PointValue.of(9),
                PointValue.of(true), PointValue.of(70_000), PointValue.of(true));
        assertThat(samples.get(2).registers()).contains(RegisterValues.of(0x1170, 1));
        assertThat(samples.get(2).request()).contains(new ReadRequest(UNIT, FunctionCode.READ_HOLDING_REGISTERS, 1, 3));
        assertThat(samples.get(1).registers()).isEmpty();
        assertThat(samples.get(1).request()).contains(new ReadRequest(UNIT, FunctionCode.READ_COILS, 4, 1));
        assertThat(device.log).containsExactly("3:1+3", "1:4+1");
        assertThat(get(unit.read(ReadPlan.of(List.of())))).isEmpty();
    }

    @Test
    void aRefusedRequestIsRememberedUntilThePlanForgetsIt() throws Exception {
        device.missing = 1;
        ReadPlan plan = ReadPlan.of(List.of(hr("a", 0), hr("bad", 1), hr("c", 2)));
        for (int i = 0; i < 2; i++) {
            List<Sample> samples = get(unit.read(plan));
            assertThat(samples.get(0).value()).isPresent();
            assertThat(samples.get(1).failure()).get().isInstanceOf(ModbusExceptionResponse.class);
            assertThat(samples.get(1).attempted()).isTrue();
            assertThat(samples.get(2).value()).isPresent();
        }
        assertThat(device.log).containsExactly("3:0+3", "3:0+1", "3:1+1", "3:2+1", "3:0+1", "3:1+1", "3:2+1");
        // Another unit can have this register.
        device.log.clear();
        device.missing = -1;
        get(client.unit(new UnitId(2)).read(plan));
        plan.forgetRefusals();
        get(unit.read(plan));
        assertThat(device.log).containsExactly("3:0+3", "3:0+3");
    }

    @Test
    void theApplicationChoosesTheExceptionsThatSplit() throws Exception {
        List<Point> points = List.of(hr("a", 0), hr("b", 1));
        device.exception = 4;
        get(unit.read(ReadPlan.of(points)));
        assertThat(device.log).containsExactly("3:0+2");
        device.log.clear();
        get(unit.read(ReadPlan.builder(points).splitOn(ExceptionCode.SERVER_DEVICE_FAILURE).build()));
        assertThat(device.log).containsExactly("3:0+2", "3:0+1", "3:1+1");
        device.log.clear();
        device.exception = 2;
        get(unit.read(ReadPlan.builder(points).splitOn().build()));
        assertThat(device.log).containsExactly("3:0+2");
    }

    @Test
    void aSilentUnitCostsOneRequestAndTheOtherUnitsGoOn() throws Exception {
        List<Point> points = List.of(hr("a", 0), hr("b", 10),
                Point.holdingRegister("other", 0).unit(new UnitId(2)).build(), hr("c", 20));
        device.silentUnits.add(1);
        List<Sample> samples = get(unit.read(ReadPlan.of(points)));
        assertThat(samples).extracting(Sample::attempted).containsExactly(true, false, true, false);
        assertThat(samples.get(0).failure()).get().isInstanceOf(ModbusTimeoutException.class);
        assertThat(samples.get(1).failure()).get().isInstanceOf(ModbusConnectionException.class)
                .satisfies(e -> assertThat(e.delivery()).isEqualTo(Delivery.NOT_SENT))
                .satisfies(e -> assertThat(e).hasMessageContaining("not attempted")
                        .hasCauseInstanceOf(ModbusTimeoutException.class));
        assertThat(samples.get(2).value()).isPresent();
        assertThat(device.units).containsExactly(1, 2);

        device.units.clear();
        assertThat(get(unit.read(ReadPlan.builder(points).stopWhenSilent(false).build()))).allMatch(Sample::attempted);
        assertThat(device.units).hasSize(4);
    }

    @Test
    void gatewayExceptionsStopTheUnitAndOtherExceptionsDoNot() throws Exception {
        List<Point> points = List.of(hr("a", 0), hr("b", 10));
        for (int code : new int[] {10, 11}) {
            device.log.clear();
            device.exception = code;
            assertThat(get(unit.read(ReadPlan.of(points)))).extracting(Sample::attempted).containsExactly(true, false);
            assertThat(device.log).hasSize(1);
        }
        device.log.clear();
        device.exception = 6;
        assertThat(get(unit.read(ReadPlan.of(points)))).allMatch(Sample::attempted);
        assertThat(device.log).hasSize(2);
    }

    @Test
    void aLostConnectionStopsAllUnits() throws Exception {
        List<Point> points = List.of(hr("a", 0), Point.holdingRegister("other", 0).unit(new UnitId(2)).build());
        ReadPlan plan = ReadPlan.of(points);
        client.close();
        List<Sample> samples = get(unit.read(plan));
        assertThat(samples).extracting(Sample::attempted).containsExactly(true, false);
        assertThat(samples).allSatisfy(s -> assertThat(s.failure()).get()
                .isInstanceOf(ModbusConnectionException.class));
    }

    @Test
    void theSizeOfARequestHasALimit() throws Exception {
        List<Point> points = IntStream.range(0, 10).mapToObj(i -> hr("p" + i, i)).toList();
        get(unit.read(ReadPlan.builder(points).maxRegisters(4).build()));
        assertThat(device.log).containsExactly("3:0+4", "3:4+4", "3:8+2");
        device.log.clear();
        List<Point> bits = IntStream.range(0, 10).mapToObj(i -> Point.coil("p" + i, i * 2).build()).toList();
        get(unit.read(ReadPlan.builder(bits).maxGap(1).maxBits(8).build()));
        assertThat(device.log).containsExactly("1:0+7", "1:8+7", "1:16+3");
        ReadPlan.Builder builder = ReadPlan.builder(List.of(Point.holdingRegister("w", 0).type(ValueType.INT64)
                .wordOrder(WordOrder.ABCD).build()));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxRegisters(3).build())
                .withMessageContaining("w has 4");
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxRegisters(0));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxRegisters(126));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxBits(2001));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxGap(-1));
        List<Point> many = IntStream.rangeClosed(0, ReadPlan.MAX_POINTS).mapToObj(i -> hr("p" + i, 0)).toList();
        assertThatIllegalArgumentException().isThrownBy(() -> ReadPlan.of(many));
    }

    @Test
    void aCancelStopsThePlan() throws Exception {
        device.silent = true;
        var stage = unit.read(ReadPlan.builder(List.of(hr("a", 0), hr("b", 10))).stopWhenSilent(false).build())
                .toCompletableFuture();
        while (device.log.isEmpty()) {
            Thread.sleep(5);
        }
        stage.cancel(false);
        Thread.sleep(600);
        assertThat(device.log).hasSize(1);
        // The place of the cancelled request is free.
        device.silent = false;
        get(unit.readHoldingRegisters(0, 1));
    }

    @Test
    void aReceiverThatThrowsFailsTheStage() {
        IllegalStateException bug = new IllegalStateException("bug");
        ReadPlan plan = ReadPlan.of(List.of(hr("a", 0), hr("b", 10)));
        assertThatExceptionOfType(ExecutionException.class).isThrownBy(() -> get(unit.read(plan, s -> {
            throw bug;
        }))).withCause(bug);
        assertThat(device.log).containsExactly("3:0+1");
    }

    /** Requests that fail at once do not fill the stack. */
    @Test
    void aLargePlanOnAClosedLineEnds() throws Exception {
        List<Point> points = IntStream.range(0, 10_000).mapToObj(i -> hr("p" + i, i * 2)).toList();
        try (ModbusClient serial = ModbusClient.serial(() -> PipeChannel.pair()[0], SerialMode.RTU,
                SerialSettings.DEFAULT).build()) {
            List<Sample> samples = get(serial.unit(UnitId.BROADCAST).read(ReadPlan.of(points)));
            assertThat(samples).hasSize(10_000).allSatisfy(s -> assertThat(s.failure()).get()
                    .isInstanceOf(ModbusProtocolException.class));
        }
    }

    @Test
    void aSampleWithoutARequestWasAttemptedIfItHasAValue() {
        Point p = hr("a", 0);
        java.time.Instant now = java.time.Instant.EPOCH;
        assertThat(new Sample(p, now, java.util.Optional.of(PointValue.of(1)), java.util.Optional.empty()).attempted())
                .isTrue();
        assertThat(new Sample(p, now, java.util.Optional.empty(), java.util.Optional.of(
                new ModbusTimeoutException("t"))).attempted()).isFalse();
    }

    @Test
    void aPollerTakesAUnitAndLimitsItsRequests() throws Exception {
        List<Point> points = IntStream.range(0, 4).mapToObj(i -> hr("p" + i, i)).toList();
        Poller.Builder builder = Poller.of(unit).maxBlock(2, 8).stopWhenSilent(false);
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxBlock(0, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxBlock(1, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxBlock(126, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxBlock(1, 2001));
        try (Poller poller = builder.start()) {
            get(poller.read(points));
        }
        assertThat(device.log).containsExactly("3:0+2", "3:2+2");
    }
}
