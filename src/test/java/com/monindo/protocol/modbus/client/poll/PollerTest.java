package com.monindo.protocol.modbus.client.poll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.ModbusException;
import com.monindo.protocol.modbus.ModbusExceptionResponse;
import com.monindo.protocol.modbus.ModbusProtocolException;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.WordOrder;
import com.monindo.protocol.modbus.client.FakeDevice;
import com.monindo.protocol.modbus.client.ModbusClient;
import com.monindo.protocol.modbus.points.Point;
import com.monindo.protocol.modbus.points.PointValue;
import com.monindo.protocol.modbus.points.ValueType;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import com.monindo.protocol.modbus.serial.SocketSerialChannel;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
@SuppressWarnings("try") // a poller that a test only keeps open is never referenced
class PollerTest {

    private static final UnitId UNIT = new UnitId(1);
    private static final Duration FAST = Duration.ofMillis(100);

    private FakeDevice device;
    private ModbusClient client;

    @BeforeEach
    void start() throws Exception {
        device = new FakeDevice();
        client = ModbusClient.tcp("127.0.0.1", device.port()).requestTimeout(Duration.ofSeconds(2)).build();
        get(client.connect());
    }

    @AfterEach
    void stop() throws IOException {
        client.close();
        device.close();
    }

    private static <T> T get(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(20, TimeUnit.SECONDS);
    }

    private static Point hr(String name, int address) {
        return Point.holdingRegister(name, address).build();
    }

    private static Sample next(BlockingQueue<Sample> queue) throws InterruptedException {
        Sample sample = queue.poll(10, TimeUnit.SECONDS);
        assertThat(sample).as("a sample").isNotNull();
        return sample;
    }

    private static int code(Sample sample) {
        return ((ModbusExceptionResponse) sample.failure().orElseThrow()).exceptionCode().value();
    }

    @Test
    void plansByUnitTableGapAndLimit() {
        List<Block> blocks = Block.plan(List.of(hr("b", 1), hr("a", 0), hr("c", 4), hr("overlap", 4),
                Point.inputRegister("i", 2).build(), Point.holdingRegister("u", 2).unit(new UnitId(9)).build()),
                UNIT, 0, 125, 2000);
        assertThat(blocks).extracting(Block::start, Block::quantity).containsExactly(
                org.assertj.core.groups.Tuple.tuple(0, 2), org.assertj.core.groups.Tuple.tuple(4, 1),
                org.assertj.core.groups.Tuple.tuple(2, 1), org.assertj.core.groups.Tuple.tuple(2, 1));
        assertThat(Block.plan(List.of(hr("a", 0), hr("c", 4)), UNIT, 3, 125, 2000)).singleElement()
                .extracting(Block::quantity).isEqualTo(5);
        List<Point> many = IntStream.range(0, 130).mapToObj(i -> hr("p" + i, i)).toList();
        assertThat(Block.plan(many, UNIT, 0, 125, 2000)).extracting(Block::quantity).containsExactly(125, 5);
    }

    @Test
    void readsEveryTableAndType() throws Exception {
        device.holding[10] = 0x1170;
        device.holding[11] = 0x0001;
        device.input[0] = 215;
        device.bits[3] = true;
        Point energy = Point.holdingRegister("energy", 10).type(ValueType.UINT32).wordOrder(WordOrder.CDAB).build();
        Point temperature = Point.inputRegister("temperature", 0).build();
        Point run = Point.coil("run", 3).build();
        Point alarm = Point.discreteInput("alarm", 4).build();
        try (Poller poller = Poller.of(client, UNIT).start()) {
            assertThat(get(poller.read(List.of(energy, temperature, run, alarm))))
                    .extracting(s -> s.value().orElseThrow())
                    .containsExactly(PointValue.of(70_000), PointValue.of(215), PointValue.of(true),
                            PointValue.of(false));
            assertThat(poller.latest("energy")).isEmpty();
        }
        assertThat(device.log).containsExactly("3:10+2", "4:0+1", "1:3+1", "2:4+1");
    }

    @Test
    void reportsChangesAndKeepsTheLastValues() throws Exception {
        BlockingQueue<Sample> samples = new LinkedBlockingQueue<>();
        BlockingQueue<Sample> changes = new LinkedBlockingQueue<>();
        try (Poller poller = Poller.of(client, UNIT).every(FAST, List.of(hr("a", 0))).onSample(samples::add)
                .onChange(changes::add).start()) {
            assertThat(next(changes).value()).contains(PointValue.of(0));
            next(samples);
            next(samples);
            next(samples);
            assertThat(changes).isEmpty();
            device.holding[0] = 7;
            assertThat(next(changes).value()).contains(PointValue.of(7));
            device.exception = 4;
            assertThat(code(next(changes))).isEqualTo(4);
            device.exception = 6;
            assertThat(code(next(changes))).isEqualTo(6);
            assertThat(poller.latest("a").orElseThrow().value()).isEmpty();
            assertThat(poller.lastGood("a").orElseThrow().value()).contains(PointValue.of(7));
            assertThat(poller.lastGood("none")).isEmpty();
            device.exception = 0;
            assertThat(next(changes).value()).contains(PointValue.of(7));
        }
    }

    @Test
    void readsOneByOneAfterARefusedBlockAndRemembersIt() throws Exception {
        device.missing = 1;
        BlockingQueue<Sample> samples = new LinkedBlockingQueue<>();
        try (Poller poller = Poller.of(client, UNIT).every(FAST, List.of(hr("a", 0), hr("bad", 1), hr("c", 2)))
                .onSample(samples::add).start()) {
            for (int cycle = 0; cycle < 2; cycle++) {
                assertThat(next(samples).value()).isPresent();
                assertThat(code(next(samples))).isEqualTo(2);
                assertThat(next(samples).value()).isPresent();
            }
        }
        assertThat(device.log).startsWith("3:0+3", "3:0+1", "3:1+1", "3:2+1", "3:0+1", "3:1+1");
    }

    @Test
    void aBusyDeviceDoesNotSplitBlocks() throws Exception {
        device.exception = 6;
        BlockingQueue<Sample> samples = new LinkedBlockingQueue<>();
        try (Poller poller = Poller.of(client, UNIT).every(FAST, List.of(hr("a", 0), hr("b", 1)))
                .onSample(samples::add).start()) {
            assertThat(code(next(samples))).isEqualTo(6);
            assertThat(code(next(samples))).isEqualTo(6);
            next(samples);
        }
        assertThat(device.log).allMatch("3:0+2"::equals);
    }

    @Test
    void pollingContinuesAfterFailuresAndListenerErrors() throws Exception {
        BlockingQueue<Sample> samples = new LinkedBlockingQueue<>();
        try (Poller poller = Poller.of(client, UNIT).every(FAST, List.of(hr("a", 0))).onSample(s -> {
            samples.add(s);
            throw new IllegalStateException("listener");
        }).start()) {
            next(samples);
            device.drop();   // the client opens a new connection by itself
            device.silent = true;
            Sample sample = next(samples);
            while (sample.value().isPresent()) {
                sample = next(samples);
            }
            device.silent = false;
            while (sample.failure().isPresent()) {
                sample = next(samples);
            }
        }
    }

    @Test
    void aSlowCycleSkipsPeriods() throws Exception {
        BlockingQueue<Long> times = new LinkedBlockingQueue<>();
        try (Poller poller = Poller.of(client, UNIT).every(FAST, List.of(hr("a", 0))).onSample(s -> {
            times.add(System.nanoTime());
            if (times.size() == 1) {
                LockSupportPause.millis(450);
            }
        }).start()) {
            Thread.sleep(1_000);
        }
        // Ten periods in one second: the slow first cycle loses four of them, with no burst to catch up.
        assertThat(times.size()).isBetween(3, 8);
    }

    @Test
    void closeStopsTheGroupsEvenDuringARequest() throws Exception {
        device.silent = true;
        BlockingQueue<Sample> samples = new LinkedBlockingQueue<>();
        Poller poller = Poller.of(client, UNIT).every(FAST, List.of(hr("a", 0))).onSample(samples::add).start();
        CompletionStage<List<Sample>> read = poller.read(List.of(hr("b", 1)));
        Thread.sleep(200);
        poller.close();
        poller.close();
        assertThatExceptionOfType(CompletionException.class).isThrownBy(() -> read.toCompletableFuture().join())
                .withCauseInstanceOf(ModbusConnectionException.class);
        assertThatExceptionOfType(CompletionException.class)
                .isThrownBy(() -> poller.read(List.of()).toCompletableFuture().join());
        for (Point p : List.of(hr("a", 0), Point.coil("c", 0).build())) {
            PointValue value = p.table().bits() ? PointValue.of(true) : PointValue.of(1);
            assertThatExceptionOfType(CompletionException.class)
                    .isThrownBy(() -> poller.write(p, value).toCompletableFuture().join())
                    .withCauseInstanceOf(ModbusConnectionException.class);
        }
        assertThat(samples.poll(300, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void writesWithTheFunctionThatFits() throws Exception {
        Point one = hr("one", 5);
        Point two = Point.holdingRegister("two", 6).type(ValueType.FLOAT32).wordOrder(WordOrder.ABCD).build();
        try (Poller poller = Poller.of(client, UNIT).start()) {
            get(poller.write(one, PointValue.of(9)));
            get(poller.write(two, PointValue.of(1)));
            get(poller.write(Point.coil("c", 2).build(), PointValue.of(true)));
            assertThat(device.log).containsExactly("6:5", "16:6+2", "5:2");
            assertThat(device.holding[5]).isEqualTo(9);
            assertThat(device.holding[6]).isEqualTo(0x3F80);
            assertThat(device.bits[2]).isTrue();
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> poller.write(Point.inputRegister("i", 0).build(), PointValue.of(1)));
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> poller.write(Point.coil("c", 2).build(), PointValue.of(1)));
            assertThatIllegalArgumentException().isThrownBy(() -> poller.write(one, PointValue.of(-1)));
        }
    }

    @Test
    void aUnitThatASerialLineCannotReadGivesAFailedSample() throws Exception {
        try (ModbusClient serial = ModbusClient.serial(() -> SocketSerialChannel.connectTo(
                        new InetSocketAddress("127.0.0.1", device.port()), Duration.ofSeconds(2)), SerialMode.RTU,
                        SerialSettings.DEFAULT).build();
                Poller poller = Poller.of(serial, new UnitId(0)).start()) {
            get(serial.connect());
            assertThat(get(poller.read(List.of(hr("a", 0))))).singleElement()
                    .satisfies(s -> assertThat(s.failure()).get().isInstanceOf(ModbusProtocolException.class));
        }
    }

    @Test
    void refusesSettingsOutOfRange() {
        Poller.Builder builder = Poller.of(client, UNIT);
        List<Point> a = List.of(hr("a", 0));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.every(Duration.ofMillis(99), a));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.every(Duration.ofDays(2), a));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.every(FAST, List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.every(FAST, List.of(hr("x", 0), hr("x", 1))));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxGap(-1));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxGap(2001));
        List<Point> many = IntStream.rangeClosed(0, 10_000).mapToObj(i -> hr("p" + i, 0)).toList();
        assertThatIllegalArgumentException().isThrownBy(() -> builder.every(FAST, many));
        builder.maxGap(2000).every(FAST, a);
        assertThatIllegalArgumentException().isThrownBy(() -> builder.every(FAST, a));
        for (int i = 1; i < 64; i++) {
            builder.every(FAST, List.of(hr("g" + i, 0)));
        }
        assertThatIllegalArgumentException().isThrownBy(() -> builder.every(FAST, List.of(hr("z", 0))));
        builder.start().close();
        assertThatIllegalStateException().isThrownBy(builder::start);
        try (Poller poller = Poller.of(client, UNIT).start()) {
            assertThatIllegalArgumentException().isThrownBy(() -> poller.read(many));
        }
        Point p = a.get(0);
        assertThatIllegalArgumentException().isThrownBy(() -> new Sample(p, java.time.Instant.EPOCH,
                java.util.Optional.empty(), java.util.Optional.<ModbusException>empty()));
    }

    /** A pause without a checked exception, for a listener. */
    private static final class LockSupportPause {
        static void millis(long millis) {
            java.util.concurrent.locks.LockSupport.parkNanos(Duration.ofMillis(millis).toNanos());
        }
    }
}
