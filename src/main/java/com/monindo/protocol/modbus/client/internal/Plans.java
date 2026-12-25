package com.monindo.protocol.modbus.client.internal;

import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.client.ModbusUnit;
import com.monindo.protocol.modbus.client.poll.ReadPlan;
import com.monindo.protocol.modbus.client.poll.Sample;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Lets a unit view run a read plan, which is in another package, without a public method for it. This package is not
 * exported.
 */
public final class Plans {

    /** Runs a plan. */
    @FunctionalInterface
    public interface Runner {

        /**
         * Reads the points of a plan once.
         *
         * @param plan  the plan
         * @param units gives the view for each unit
         * @param unit  the unit of the points that name none
         * @param each  gets each result as soon as it is there
         * @return a stage with all the results
         */
        CompletionStage<List<Sample>> run(ReadPlan plan, Function<UnitId, ModbusUnit> units, UnitId unit,
                Consumer<Sample> each);
    }

    private static volatile Runner runner;

    private Plans() {
    }

    /**
     * Sets what runs the plans. The class of the plans does it when it is loaded.
     *
     * @param plans the runner
     */
    public static void set(Runner plans) {
        runner = plans;
    }

    /**
     * Gives what runs the plans.
     *
     * @return the runner; the caller has a plan, so the class of the plans is loaded
     */
    public static Runner get() {
        return Objects.requireNonNull(runner, "runner");
    }
}
