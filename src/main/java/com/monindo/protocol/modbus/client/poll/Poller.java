package com.monindo.protocol.modbus.client.poll;

import com.monindo.protocol.modbus.CoilValues;
import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.ModbusException;
import com.monindo.protocol.modbus.ModbusExceptionResponse;
import com.monindo.protocol.modbus.ModbusProtocolException;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.client.ModbusClient;
import com.monindo.protocol.modbus.points.Point;
import com.monindo.protocol.modbus.points.PointValue;
import com.monindo.protocol.modbus.points.Table;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Reads points of a device on a schedule, keeps the last result of each, and writes points.
 *
 * {@snippet class=JavadocSnippetsTest region=poller}
 *
 * <h2 id="requests">Requests</h2>
 * Points of one unit and one table that are next to each other share a read request, up to 125 registers or 2000
 * bits. A point is never split. By default, a request reads no address that is not of a point:
 * {@link Builder#maxGap(int)} changes this. If the device answers a merged request with exception 02 (illegal data
 * address) or 03 (illegal data value), the group reads these points one by one from then on. Values of one request
 * come from one response. Values of two requests are not a consistent snapshot.
 *
 * <h2 id="schedule">Schedule</h2>
 * Each call of {@link Builder#every(Duration, Collection) every} makes a group with its own period. A group reads at
 * once when it starts, then at each period. It sends one request at a time, and never overlaps itself. When a cycle
 * is longer than the period, the group skips the periods that it missed.
 *
 * <p>A failure, such as a lost connection, gives failed samples, and the polling continues.
 *
 * <h2 id="threads">Threads and lifecycle</h2>
 * The class is thread-safe. Each group has one virtual thread, which calls the listeners one sample at a time. A slow
 * listener delays its group only. A listener that throws a {@link RuntimeException} does not stop the polling.
 *
 * <p>{@link #close()} stops the polling. It does not close the client, and it does not wait for a listener that runs.
 */
public final class Poller implements AutoCloseable {

    private static final int MAX_GROUPS = 64;
    private static final int MAX_POINTS = 10_000;
    private static final System.Logger LOG = System.getLogger("com.monindo.protocol.modbus.client.poll");

    private final ModbusClient client;
    private final UnitId unit;
    private final int maxGap;
    private final Consumer<Sample> onSample;
    private final Consumer<Sample> onChange;
    private final Map<String, Sample> latest = new ConcurrentHashMap<>();
    private final Map<String, Sample> lastGood = new ConcurrentHashMap<>();
    private final CompletableFuture<Void> closed = new CompletableFuture<>();
    /** The requests that wait for an answer: at most one for each group and for each running read. */
    private final Set<CompletableFuture<?>> inFlight = ConcurrentHashMap.newKeySet();

    private Poller(Builder b) {
        this.client = b.client;
        this.unit = b.unit;
        this.maxGap = b.maxGap;
        this.onSample = b.onSample;
        this.onChange = b.onChange;
    }

    /**
     * Starts the settings of a poller.
     *
     * @param client a client; connect it before {@link Builder#start()}, or the first samples fail
     * @param unit   the unit of each point that names none
     * @return a new builder
     */
    public static Builder of(ModbusClient client, UnitId unit) {
        return new Builder(Objects.requireNonNull(client, "client"), Objects.requireNonNull(unit, "unit"));
    }

    /**
     * Gives the last result of a scheduled point.
     *
     * @param name the name of the point
     * @return the last sample, or empty before the first one and for a name that is not scheduled
     */
    public Optional<Sample> latest(String name) {
        return Optional.ofNullable(latest.get(Objects.requireNonNull(name, "name")));
    }

    /**
     * Gives the last successful result of a scheduled point. After a failure, it tells the last value that the device
     * gave, and its age.
     *
     * @param name the name of the point
     * @return the last sample with a value, or empty if there was none
     */
    public Optional<Sample> lastGood(String name) {
        return Optional.ofNullable(lastGood.get(Objects.requireNonNull(name, "name")));
    }

    /**
     * Reads points once, with the same merging as a group. It does not change {@link #latest latest} and calls no
     * listener.
     *
     * @param points at most 10 000 points
     * @return a stage that completes with one sample for each point, in the order of the requests; a failed read is a
     *         sample with a failure, not a failed stage. The stage fails with a {@link ModbusConnectionException} if
     *         the poller is closed
     * @throws IllegalArgumentException if there are too many points
     */
    public CompletionStage<List<Sample>> read(Collection<Point> points) {
        List<Point> copy = List.copyOf(points);
        if (copy.size() > MAX_POINTS) {
            throw new IllegalArgumentException("at most " + MAX_POINTS + " points");
        }
        CompletableFuture<List<Sample>> result = new CompletableFuture<>();
        Thread.ofVirtual().name("modbus-poller-read").start(() -> {
            List<Sample> samples = new ArrayList<>();
            List<Block> blocks = new ArrayList<>(Block.plan(copy, unit, maxGap));
            if (!closed.isDone() && cycle(blocks, samples::add)) {
                result.complete(samples);
            } else {
                result.completeExceptionally(new ModbusConnectionException("the poller is closed"));
            }
        });
        return result;
    }

    /**
     * Writes a point with one request: function 05 for a coil, 06 for one register, 16 for several. The client sends
     * it once and never again. After a time-out, the write can have been done or not: read the point to know.
     *
     * @param point a coil or a holding register point
     * @param value the value in the units of the point
     * @return the stage of the client operation; it fails with a {@link ModbusConnectionException} if the poller is
     *         closed
     * @throws IllegalArgumentException if a client cannot write the table, the value does not fit the point, or the
     *                                  point has more than 123 registers
     */
    public CompletionStage<Void> write(Point point, PointValue value) {
        Objects.requireNonNull(value, "value");
        if (!point.table().writable()) {
            throw new IllegalArgumentException("a client cannot write " + point.table().label());
        }
        UnitId to = point.unit().orElse(unit);
        if (point.table() == Table.COIL) {
            if (!(value instanceof PointValue.Bit bit)) {
                throw new IllegalArgumentException("a coil takes a bit");
            }
            return closed.isDone() ? refused() : client.writeSingleCoil(to, point.address(), bit.value());
        }
        RegisterValues registers = point.encode(value);
        if (closed.isDone()) {
            return refused();
        }
        return registers.size() == 1 ? client.writeSingleRegister(to, point.address(), registers.get(0))
                : client.writeMultipleRegisters(to, point.address(), registers);
    }

    private static CompletionStage<Void> refused() {
        return CompletableFuture.failedFuture(new ModbusConnectionException("the poller is closed"));
    }

    /** Stops the polling. A second call does nothing. */
    @Override
    public void close() {
        closed.complete(null);
        inFlight.forEach(request -> request.cancel(false));
    }

    /** The loop of one group. */
    private void run(List<Block> blocks, long period) {
        long next = System.nanoTime();
        while (!closed.isDone()) {
            try {
                if (!cycle(blocks, this::publish)) {
                    return;
                }
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "a poll cycle failed", e);
            }
            long now = System.nanoTime();
            next += period;
            if (next <= now) {
                next += ((now - next) / period + 1) * period;
            }
            if (closedWithin(next - now)) {
                return;
            }
        }
    }

    private boolean closedWithin(long nanos) {
        try {
            closed.get(nanos, TimeUnit.NANOSECONDS);
            return true;
        } catch (TimeoutException due) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return true;
        } catch (ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Sends the requests of a list of blocks, and replaces a block that the device refuses by one block for each of
     * its points.
     *
     * @return {@code false} if the poller closed before the end
     */
    private boolean cycle(List<Block> blocks, Consumer<Sample> sink) {
        for (int i = 0; i < blocks.size(); i++) {
            Block block = blocks.get(i);
            List<Sample> samples = new ArrayList<>(block.points().size());
            try {
                if (!request(block, samples)) {
                    return false;
                }
            } catch (ModbusExceptionResponse e) {
                int code = e.exceptionCode().value();
                if (block.points().size() > 1 && (code == 2 || code == 3)) {
                    blocks.remove(i);
                    blocks.addAll(i, block.points().stream().map(p -> Block.of(block.unit(), p)).toList());
                    i--;
                    continue;
                }
                failed(block, e, samples);
            } catch (ModbusException e) {
                failed(block, e, samples);
            }
            samples.forEach(sink);
        }
        return true;
    }

    private static void failed(Block block, ModbusException failure, List<Sample> samples) {
        Instant now = Instant.now();
        block.points().forEach(p -> samples.add(new Sample(p, now, Optional.empty(), Optional.of(failure))));
    }

    /** Adds a sample for each point of the block; {@code false} if the poller closed. */
    private boolean request(Block block, List<Sample> samples) {
        if (block.table().bits()) {
            Optional<CoilValues> answer = await(() -> block.table() == Table.COIL
                    ? client.readCoils(block.unit(), block.start(), block.quantity())
                    : client.readDiscreteInputs(block.unit(), block.start(), block.quantity()));
            answer.ifPresent(bits -> {
                Instant now = Instant.now();
                for (Point p : block.points()) {
                    PointValue value = p.decode(bits.get(p.address() - block.start()));
                    samples.add(new Sample(p, now, Optional.of(value), Optional.empty()));
                }
            });
            return answer.isPresent();
        }
        Optional<RegisterValues> answer = await(() -> block.table() == Table.HOLDING_REGISTER
                ? client.readHoldingRegisters(block.unit(), block.start(), block.quantity())
                : client.readInputRegisters(block.unit(), block.start(), block.quantity()));
        answer.ifPresent(registers -> {
            Instant now = Instant.now();
            int[] all = registers.toArray();
            for (Point p : block.points()) {
                int from = p.address() - block.start();
                PointValue value = p.decode(RegisterValues.of(java.util.Arrays.copyOfRange(all, from,
                        from + p.length())));
                samples.add(new Sample(p, now, Optional.of(value), Optional.empty()));
            }
        });
        return answer.isPresent();
    }

    /** The answer of a request, or empty if the poller closed first. */
    private <T> Optional<T> await(Supplier<CompletionStage<T>> call) {
        CompletableFuture<T> request;
        try {
            request = call.get().toCompletableFuture();
        } catch (IllegalArgumentException e) {
            // A unit that this line cannot read, for example a broadcast on a serial line.
            throw new ModbusProtocolException(e.getMessage());
        }
        inFlight.add(request);
        try {
            // close() completes `closed` before it cancels, so a request added after that is cancelled here.
            if (closed.isDone()) {
                request.cancel(false);
                return Optional.empty();
            }
            return Optional.of(request.join());
        } catch (CancellationException e) {
            if (closed.isDone()) {
                return Optional.empty();
            }
            throw e;
        } catch (CompletionException e) {
            if (e.getCause() instanceof ModbusException failure) {
                throw failure;
            }
            throw e;
        } finally {
            inFlight.remove(request);
        }
    }

    private void publish(Sample sample) {
        if (closed.isDone()) {
            return;
        }
        String name = sample.point().name();
        Sample before = latest.put(name, sample);
        if (sample.value().isPresent()) {
            lastGood.put(name, sample);
        }
        notify(onSample, sample);
        if (before == null || changed(before, sample)) {
            notify(onChange, sample);
        }
    }

    private static boolean changed(Sample before, Sample now) {
        return !before.value().equals(now.value())
                || !before.failure().map(Poller::kind).equals(now.failure().map(Poller::kind));
    }

    /** What makes two failures the same: their type and, for an exception response, the code. */
    private static String kind(ModbusException failure) {
        return failure.getClass().getName()
                + (failure instanceof ModbusExceptionResponse r ? " " + r.exceptionCode().value() : "");
    }

    private void notify(Consumer<Sample> listener, Sample sample) {
        if (listener != null && !closed.isDone()) {
            try {
                listener.accept(sample);
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "a poller listener failed", e);
            }
        }
    }

    /** The settings of a poller. A builder is not thread-safe, and {@link #start()} can be called once. */
    public static final class Builder {

        private record Group(long period, List<Point> points) {
        }

        private final ModbusClient client;
        private final UnitId unit;
        private final List<Group> groups = new ArrayList<>();
        private final Map<String, Point> names = new HashMap<>();
        private int maxGap;
        private Consumer<Sample> onSample;
        private Consumer<Sample> onChange;
        private boolean started;

        private Builder(ModbusClient client, UnitId unit) {
            this.client = client;
            this.unit = unit;
        }

        /**
         * Adds a group of points with its period.
         *
         * @param period 100 ms to 1 d
         * @param points at least one point; a name is in one group only, once
         * @return this builder
         * @throws IllegalArgumentException if the period is out of range, the group is empty, a name is used twice,
         *                                  there are more than 64 groups, or more than 10 000 points
         */
        public Builder every(Duration period, Collection<Point> points) {
            if (period.compareTo(Duration.ofMillis(100)) < 0 || period.compareTo(Duration.ofDays(1)) > 0) {
                throw new IllegalArgumentException("period out of range 100 ms to 1 d: " + period);
            }
            List<Point> copy = List.copyOf(points);
            if (copy.isEmpty() || groups.size() == MAX_GROUPS || names.size() + copy.size() > MAX_POINTS) {
                throw new IllegalArgumentException("a poller has 1 to " + MAX_GROUPS + " groups with 1 to "
                        + MAX_POINTS + " points together");
            }
            Map<String, Point> added = new HashMap<>();
            for (Point p : copy) {
                if (names.containsKey(p.name()) || added.put(p.name(), p) != null) {
                    throw new IllegalArgumentException("two points have the name " + p.name());
                }
            }
            names.putAll(added);
            groups.add(new Group(period.toNanos(), copy));
            return this;
        }

        /**
         * Permits a request to read addresses between two points, and to ignore them. Default 0. Read the manual of
         * the device first: a device can refuse such an address, or change it when it is read.
         *
         * @param items the most registers or bits between two points of one request, 0 to 2000
         * @return this builder
         * @throws IllegalArgumentException if the number is out of range
         */
        public Builder maxGap(int items) {
            if (items < 0 || items > Table.COIL.maxRead()) {
                throw new IllegalArgumentException("gap out of range 0-2000: " + items);
            }
            this.maxGap = items;
            return this;
        }

        /**
         * Sets the receiver of every result. Default: none.
         *
         * @param listener the listener; a second call replaces the first
         * @return this builder
         */
        public Builder onSample(Consumer<Sample> listener) {
            this.onSample = Objects.requireNonNull(listener, "listener");
            return this;
        }

        /**
         * Sets the receiver of changes: the first result of each point, then each result with another value, or
         * another type of failure or exception code. Default: none.
         *
         * @param listener the listener; a second call replaces the first
         * @return this builder
         */
        public Builder onChange(Consumer<Sample> listener) {
            this.onChange = Objects.requireNonNull(listener, "listener");
            return this;
        }

        /**
         * Creates the poller and starts its groups. A poller without a group only {@linkplain Poller#read reads} and
         * {@linkplain Poller#write writes} on demand.
         *
         * @return the running poller; close it to stop
         * @throws IllegalStateException if this builder started a poller before
         */
        public Poller start() {
            if (started) {
                throw new IllegalStateException("the builder started a poller before");
            }
            started = true;
            Poller poller = new Poller(this);
            for (int i = 0; i < groups.size(); i++) {
                Group group = groups.get(i);
                List<Block> blocks = new ArrayList<>(Block.plan(group.points(), unit, maxGap));
                Thread.ofVirtual().name("modbus-poller-" + i).start(() -> poller.run(blocks, group.period()));
            }
            return poller;
        }
    }
}
