package com.monindo.protocol.modbus.client.poll;

import com.monindo.protocol.modbus.ExceptionCode;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.client.internal.Plans;
import com.monindo.protocol.modbus.points.Point;
import com.monindo.protocol.modbus.points.Table;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The requests that read a list of points, made once and used for each cycle. A plan has no schedule: the application
 * decides when to read. {@link Poller} reads on a schedule.
 *
 * {@snippet class=JavadocSnippetsTest region=read-plan}
 *
 * <h2 id="requests">Requests</h2>
 * Points of one unit and one table that are next to each other share a request, up to 125 registers or 2000 bits. A
 * point is never split. Values of one request come from one response. Values of two requests are not a consistent
 * snapshot. The requests of a plan go one at a time.
 *
 * <h2 id="refusals">Refused requests</h2>
 * A device can refuse a merged request, because one address in it does not exist. After exception 02 (illegal data
 * address) or 03 (illegal data value), the plan reads the points of this request one by one. It remembers this for each
 * unit as long as the plan exists, or until {@link #forgetRefusals()}.
 *
 * <h2 id="silence">A unit that does not answer</h2>
 * When a request ends with a time-out or with a gateway exception 0A or 0B, the plan does not send its other requests to
 * this unit. After a lost connection, it sends no other request at all. The points that are left fail at once:
 * {@link Sample#attempted()} is {@code false} for them. So a silent unit costs one time limit, not one for each request.
 * {@link Builder#stopWhenSilent(boolean)} turns this off. Each other failure concerns the points of its request only.
 *
 * <p>The class is thread-safe. One plan can read several units, one after the other or at the same time.
 *
 * @see com.monindo.protocol.modbus.client.ModbusUnit#read(ReadPlan)
 */
public final class ReadPlan {

    /** The most points of one plan, 10 000. */
    public static final int MAX_POINTS = 10_000;

    static {
        Plans.set((plan, units, unit, each) -> new PlanRun(plan, units, each).start(unit));
    }

    private final List<Point> points;
    private final int maxGap;
    private final int maxRegisters;
    private final int maxBits;
    private final boolean stopWhenSilent;
    private final Set<Integer> splitOn;
    /** The requests for each unit that a view reads: at most 256. A refused one is replaced by one for each point. */
    private final Map<UnitId, List<Block>> requests = new ConcurrentHashMap<>();

    private ReadPlan(Builder b) {
        this.points = List.copyOf(b.points);
        this.maxGap = b.maxGap;
        this.maxRegisters = b.maxRegisters;
        this.maxBits = b.maxBits;
        this.stopWhenSilent = b.stopWhenSilent;
        this.splitOn = Set.copyOf(b.splitOn);
    }

    /**
     * Creates a plan with the default settings.
     *
     * @param points at most 10 000 points; the results have the same order
     * @return the plan
     * @throws IllegalArgumentException if there are too many points
     */
    public static ReadPlan of(Collection<Point> points) {
        return builder(points).build();
    }

    /**
     * Starts the settings of a plan.
     *
     * @param points at most 10 000 points; the results have the same order
     * @return a new builder
     * @throws IllegalArgumentException if there are too many points
     */
    public static Builder builder(Collection<Point> points) {
        return new Builder(List.copyOf(points));
    }

    /**
     * Gives the points of the plan.
     *
     * @return an unmodifiable list, in the order of the results
     */
    public List<Point> points() {
        return points;
    }

    /**
     * Forgets the requests that the devices refused. The next read merges the points again. Use it after a change of a
     * device.
     */
    public void forgetRefusals() {
        requests.clear();
    }

    List<Block> requests(UnitId unit) {
        return requests.computeIfAbsent(unit, u -> Block.plan(points, u, maxGap, maxRegisters, maxBits));
    }

    /** Reads the points of a request one by one from now on. */
    void refused(UnitId unit, Block block) {
        requests.computeIfPresent(unit, (u, blocks) -> {
            int at = blocks.indexOf(block);
            if (at < 0) {
                return blocks;
            }
            List<Block> now = new ArrayList<>(blocks);
            now.remove(at);
            now.addAll(at, block.split());
            return List.copyOf(now);
        });
    }

    boolean splits(ExceptionCode code) {
        return splitOn.contains(code.value());
    }

    boolean stopsWhenSilent() {
        return stopWhenSilent;
    }

    /**
     * The settings of a plan. A value out of range causes an {@link IllegalArgumentException} at once. A builder is not
     * thread-safe.
     */
    public static final class Builder {

        private final List<Point> points;
        private int maxGap;
        private int maxRegisters = Table.HOLDING_REGISTER.maxRead();
        private int maxBits = Table.COIL.maxRead();
        private boolean stopWhenSilent = true;
        private final Set<Integer> splitOn = new HashSet<>(Set.of(ExceptionCode.ILLEGAL_DATA_ADDRESS.value(),
                ExceptionCode.ILLEGAL_DATA_VALUE.value()));

        private Builder(List<Point> points) {
            if (points.size() > MAX_POINTS) {
                throw new IllegalArgumentException("at most " + MAX_POINTS + " points");
            }
            this.points = points;
        }

        /**
         * Permits a request to read addresses between two points, and to ignore them. Default 0. Read the manual of the
         * device first: a device can refuse such an address, or change it when it is read.
         *
         * @param items the most registers or bits between two points of one request, 0 to 2000
         * @return this builder
         * @throws IllegalArgumentException if the number is out of range
         */
        public Builder maxGap(int items) {
            this.maxGap = range(items, 0, Table.COIL.maxRead());
            return this;
        }

        /**
         * Sets the most registers of one request. Default 125, the limit of the protocol. Some devices accept fewer.
         *
         * @param registers 1 to 125
         * @return this builder
         * @throws IllegalArgumentException if the number is out of range
         */
        public Builder maxRegisters(int registers) {
            this.maxRegisters = range(registers, 1, Table.HOLDING_REGISTER.maxRead());
            return this;
        }

        /**
         * Sets the most coils or discrete inputs of one request. Default 2000, the limit of the protocol. Some devices
         * accept fewer.
         *
         * @param bits 1 to 2000
         * @return this builder
         * @throws IllegalArgumentException if the number is out of range
         */
        public Builder maxBits(int bits) {
            this.maxBits = range(bits, 1, Table.COIL.maxRead());
            return this;
        }

        /**
         * Sets if the plan stops asking {@linkplain ReadPlan##silence a unit that does not answer}. Default
         * {@code true}.
         *
         * @param stop {@code false} to send each request, whatever happened to the others
         * @return this builder
         */
        public Builder stopWhenSilent(boolean stop) {
            this.stopWhenSilent = stop;
            return this;
        }

        /**
         * Sets the exceptions after which the plan reads the points of a merged request one by one. Default: 02 and 03.
         * With {@linkplain #stopWhenSilent(boolean) stopWhenSilent}, codes 0A and 0B stop the unit first.
         *
         * @param codes the exception codes; none to never do it
         * @return this builder
         */
        public Builder splitOn(ExceptionCode... codes) {
            splitOn.clear();
            for (ExceptionCode code : codes) {
                splitOn.add(code.value());
            }
            return this;
        }

        /**
         * Creates the plan.
         *
         * @return the plan
         * @throws IllegalArgumentException if a point needs more registers than one request may have
         */
        public ReadPlan build() {
            for (Point p : points) {
                if (!p.table().bits() && p.length() > maxRegisters) {
                    throw new IllegalArgumentException("the point " + p.name() + " has " + p.length()
                            + " registers, and a request has at most " + maxRegisters);
                }
            }
            return new ReadPlan(this);
        }

        private static int range(int value, int min, int max) {
            if (value < min || value > max) {
                throw new IllegalArgumentException("setting out of range " + min + "-" + max + ": " + value);
            }
            return value;
        }
    }
}
