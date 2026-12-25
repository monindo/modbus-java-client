package com.monindo.protocol.modbus.client.poll;

import com.monindo.protocol.modbus.Delivery;
import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.ModbusException;
import com.monindo.protocol.modbus.ModbusExceptionResponse;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.client.ModbusClient;
import com.monindo.protocol.modbus.client.ModbusUnit;
import com.monindo.protocol.modbus.points.Point;
import com.monindo.protocol.modbus.points.PointValue;
import com.monindo.protocol.modbus.points.Table;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * Reads points of a device on a schedule, keeps the last result of each, and writes points.
 *
 * {@snippet class=JavadocSnippetsTest region=poller}
 *
 * <h2 id="requests">Requests</h2>
 * Each group reads with a {@link ReadPlan}: it merges the points that are next to each other, reads the points of a
 * refused request one by one from then on, and stops asking a unit that does not answer until the next cycle.
 * {@link Builder#maxGap(int)}, {@link Builder#maxBlock(int, int)} and {@link Builder#stopWhenSilent(boolean)} set the
 * plans.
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
    private static final int MAX_POINTS = ReadPlan.MAX_POINTS;
    private static final System.Logger LOG = System.getLogger("com.monindo.protocol.modbus.client.poll");

    private final ModbusUnit unit;
    private final Settings settings;
    private final Consumer<Sample> onSample;
    private final Consumer<Sample> onChange;
    private final Map<String, Sample> latest = new ConcurrentHashMap<>();
    private final Map<String, Sample> lastGood = new ConcurrentHashMap<>();
    private final CompletableFuture<Void> closed = new CompletableFuture<>();
    /** The plans that run: at most one for each group and for each read of the application. */
    private final Set<CompletableFuture<?>> running = ConcurrentHashMap.newKeySet();

    /** How the plans of a poller merge and stop. */
    private record Settings(int maxGap, int maxRegisters, int maxBits, boolean stopWhenSilent) {

        ReadPlan plan(Collection<Point> points) {
            return ReadPlan.builder(points).maxGap(maxGap).maxRegisters(maxRegisters).maxBits(maxBits)
                    .stopWhenSilent(stopWhenSilent).build();
        }
    }

    private Poller(Builder b) {
        this.unit = b.unit;
        this.settings = b.settings();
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
        return of(client.unit(unit));
    }

    /**
     * Starts the settings of a poller with the settings of a unit.
     *
     * @param unit the unit of each point that names none; its settings apply to each point
     * @return a new builder
     */
    public static Builder of(ModbusUnit unit) {
        return new Builder(Objects.requireNonNull(unit, "unit"));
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
     * @return a stage that completes with one sample for each point, in the order of {@code points}; a failed read is a
     *         sample with a failure, not a failed stage. The stage fails with a {@link ModbusConnectionException} if
     *         the poller is closed
     * @throws IllegalArgumentException if there are too many points, or if a point does not fit in one request
     */
    public CompletionStage<List<Sample>> read(Collection<Point> points) {
        ReadPlan plan = settings.plan(points);
        if (closed.isDone()) {
            return CompletableFuture.failedFuture(refusal());
        }
        CompletableFuture<List<Sample>> result = new CompletableFuture<>();
        track(unit.read(plan)).whenComplete((samples, failure) -> {
            if (failure == null) {
                result.complete(samples);
            } else {
                result.completeExceptionally(closed.isDone() ? refusal() : failure);
            }
        });
        return result;
    }

    /** Keeps a plan that runs, so that {@link #close()} stops it. */
    private CompletableFuture<List<Sample>> track(CompletionStage<List<Sample>> stage) {
        CompletableFuture<List<Sample>> plan = stage.toCompletableFuture();
        running.add(plan);
        plan.whenComplete((samples, failure) -> running.remove(plan));
        // close() completes `closed` before it cancels, so a plan added after that is cancelled here.
        if (closed.isDone()) {
            plan.cancel(false);
        }
        return plan;
    }

    /**
     * Writes a point with one request, as {@link ModbusUnit#write(Point, PointValue)}. The client sends it once and never
     * again. After a time-out, the write can have been done or not: read the point to know.
     *
     * @param point a coil or a holding register point
     * @param value the value in the units of the point
     * @return the stage of the client operation; it fails with a {@link ModbusConnectionException} if the poller is
     *         closed
     * @throws IllegalArgumentException if a client cannot write the point, the value does not fit the point, or the
     *                                  point has more than 123 registers
     */
    public CompletionStage<Void> write(Point point, PointValue value) {
        return closed.isDone() ? CompletableFuture.failedFuture(refusal()) : unit.write(point, value);
    }

    private static ModbusConnectionException refusal() {
        return new ModbusConnectionException("the poller is closed", Delivery.NOT_SENT);
    }

    /** Stops the polling. A second call does nothing. */
    @Override
    public void close() {
        closed.complete(null);
        running.forEach(plan -> plan.cancel(false));
    }

    /** The loop of one group. */
    private void run(ReadPlan plan, long period) {
        long next = System.nanoTime();
        while (!closed.isDone()) {
            try {
                if (!cycle(plan)) {
                    return;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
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
     * Reads a plan and publishes each result as soon as it is there. The listeners run on this thread, and not on the
     * callback executor of the client.
     *
     * @return {@code false} if the poller closed before the end
     */
    private boolean cycle(ReadPlan plan) throws InterruptedException {
        // At most the points of the group, then the end.
        LinkedBlockingQueue<Optional<Sample>> samples = new LinkedBlockingQueue<>();
        CompletableFuture<List<Sample>> all = track(unit.read(plan, sample -> samples.add(Optional.of(sample))));
        all.whenComplete((result, failure) -> samples.add(Optional.empty()));
        for (Optional<Sample> next = samples.take(); next.isPresent(); next = samples.take()) {
            publish(next.get());
        }
        if (!closed.isDone()) {
            all.join();
        }
        return !closed.isDone();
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

        private final ModbusUnit unit;
        private final List<Group> groups = new ArrayList<>();
        private final Map<String, Point> names = new HashMap<>();
        private int maxGap;
        private int maxRegisters = Table.HOLDING_REGISTER.maxRead();
        private int maxBits = Table.COIL.maxRead();
        private boolean stopWhenSilent = true;
        private Consumer<Sample> onSample;
        private Consumer<Sample> onChange;
        private boolean started;

        private Builder(ModbusUnit unit) {
            this.unit = unit;
        }

        private Settings settings() {
            return new Settings(maxGap, maxRegisters, maxBits, stopWhenSilent);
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
         * Sets the largest read request. Default 125 registers and 2000 bits, the limits of the protocol. Some devices
         * accept fewer.
         *
         * @param registers the most registers of one request, 1 to 125
         * @param bits      the most coils or discrete inputs of one request, 1 to 2000
         * @return this builder
         * @throws IllegalArgumentException if a number is out of range
         */
        public Builder maxBlock(int registers, int bits) {
            if (registers < 1 || registers > Table.HOLDING_REGISTER.maxRead() || bits < 1
                    || bits > Table.COIL.maxRead()) {
                throw new IllegalArgumentException("block out of range 1-125 registers, 1-2000 bits: " + registers
                        + ", " + bits);
            }
            this.maxRegisters = registers;
            this.maxBits = bits;
            return this;
        }

        /**
         * Sets if a cycle stops asking {@linkplain ReadPlan##silence a unit that does not answer}. The next cycle asks
         * again. Default {@code true}.
         *
         * @param stop {@code false} to send each request, whatever happened to the others
         * @return this builder
         */
        public Builder stopWhenSilent(boolean stop) {
            this.stopWhenSilent = stop;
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
         * @throws IllegalStateException    if this builder started a poller before
         * @throws IllegalArgumentException if a point needs more registers than {@link #maxBlock(int, int)} permits
         */
        public Poller start() {
            if (started) {
                throw new IllegalStateException("the builder started a poller before");
            }
            List<ReadPlan> plans = groups.stream().map(group -> settings().plan(group.points())).toList();
            started = true;
            Poller poller = new Poller(this);
            for (int i = 0; i < plans.size(); i++) {
                ReadPlan plan = plans.get(i);
                long period = groups.get(i).period();
                Thread.ofVirtual().name("modbus-poller-" + i).start(() -> poller.run(plan, period));
            }
            return poller;
        }
    }
}
