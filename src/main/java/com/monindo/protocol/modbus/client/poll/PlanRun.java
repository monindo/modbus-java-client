package com.monindo.protocol.modbus.client.poll;

import com.monindo.protocol.modbus.CoilValues;
import com.monindo.protocol.modbus.Delivery;
import com.monindo.protocol.modbus.ExceptionCode;
import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.ModbusException;
import com.monindo.protocol.modbus.ModbusExceptionResponse;
import com.monindo.protocol.modbus.ModbusProtocolException;
import com.monindo.protocol.modbus.ModbusTimeoutException;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.client.ModbusUnit;
import com.monindo.protocol.modbus.points.Point;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.function.Function;

/** One read of a plan. The requests go one after the other, without a thread that waits. */
final class PlanRun {

    private final ReadPlan plan;
    private final Function<UnitId, ModbusUnit> units;
    private final Consumer<Sample> each;
    private final Sample[] samples;
    private final Deque<Block> left = new ArrayDeque<>();
    /** What stopped the requests to a unit. */
    private final Map<UnitId, ModbusException> silent = new HashMap<>();
    /** What stopped all requests, or {@code null}. */
    private ModbusException lost;
    private UnitId unit;
    private final CompletableFuture<List<Sample>> result = new CompletableFuture<>();
    private volatile CompletableFuture<?> request;

    PlanRun(ReadPlan plan, Function<UnitId, ModbusUnit> units, Consumer<Sample> each) {
        this.plan = plan;
        this.units = units;
        this.each = each;
        this.samples = new Sample[plan.points().size()];
    }

    CompletableFuture<List<Sample>> start(UnitId of) {
        unit = of;
        left.addAll(plan.requests(of));
        // Only a cancel by the application ends the result before the last request.
        result.whenComplete((all, failure) -> cancelRequest());
        run();
        return result;
    }

    private void cancelRequest() {
        CompletableFuture<?> current = request;
        if (current != null) {
            current.cancel(false);
        }
    }

    /** Sends the requests that are left. It returns when one has to wait for its answer, which calls it again. */
    private void run() {
        try {
            while (!result.isDone() && !left.isEmpty()) {
                Block block = left.poll();
                ModbusException stopped = lost == null ? silent.get(block.unit()) : lost;
                if (stopped != null) {
                    notAttempted(block, stopped);
                    continue;
                }
                CompletableFuture<?> sent = send(block);
                request = sent;
                if (result.isDone()) {
                    sent.cancel(false);
                } else if (sent.isDone()) {
                    handle(block, sent);
                } else {
                    sent.whenComplete((answer, failure) -> resume(block, sent));
                    return;
                }
            }
            if (!result.isDone()) {
                result.complete(List.of(samples));
            }
        } catch (RuntimeException e) {
            result.completeExceptionally(e);
        }
    }

    private void resume(Block block, CompletableFuture<?> sent) {
        if (result.isDone()) {
            return;
        }
        try {
            handle(block, sent);
        } catch (RuntimeException e) {
            // From the receiver of the application.
            result.completeExceptionally(e);
        }
        run();
    }

    private CompletableFuture<?> send(Block block) {
        ModbusUnit to = units.apply(block.unit());
        try {
            return (switch (block.table()) {
                case COIL -> to.readCoils(block.start(), block.quantity());
                case DISCRETE_INPUT -> to.readDiscreteInputs(block.start(), block.quantity());
                case HOLDING_REGISTER -> to.readHoldingRegisters(block.start(), block.quantity());
                case INPUT_REGISTER -> to.readInputRegisters(block.start(), block.quantity());
            }).toCompletableFuture();
        } catch (IllegalArgumentException e) {
            // A unit that this line cannot read, for example a broadcast on a serial line.
            return CompletableFuture.failedFuture(new ModbusProtocolException(e.getMessage(), Delivery.NOT_SENT, null));
        }
    }

    private void handle(Block block, CompletableFuture<?> sent) {
        try {
            answered(block, sent.join());
        } catch (CompletionException e) {
            if (!(e.getCause() instanceof ModbusException failure)) {
                throw e;
            }
            failed(block, failure);
        }
    }

    private void answered(Block block, Object answer) {
        Instant now = Instant.now();
        Optional<ReadRequest> asked = Optional.of(block.request());
        for (Block.Item item : block.points()) {
            Point point = item.point();
            int from = point.address() - block.start();
            if (answer instanceof CoilValues bits) {
                give(item, new Sample(point, now, Optional.of(point.decode(bits.get(from))), Optional.empty(),
                        Optional.empty(), asked));
            } else {
                RegisterValues registers = RegisterValues.of(Arrays.copyOfRange(((RegisterValues) answer).toArray(),
                        from, from + point.length()));
                give(item, new Sample(point, now, Optional.of(point.decode(registers)), Optional.empty(),
                        Optional.of(registers), asked));
            }
        }
    }

    private void failed(Block block, ModbusException failure) {
        if (plan.stopsWhenSilent()) {
            if (failure instanceof ModbusConnectionException) {
                lost = failure;
            } else if (saysSilent(failure)) {
                silent.put(block.unit(), failure);
            }
        }
        if (block.points().size() > 1 && lost == null && !silent.containsKey(block.unit())
                && failure instanceof ModbusExceptionResponse refused && plan.splits(refused.exceptionCode())) {
            plan.refused(unit, block);
            List<Block> single = block.split();
            for (int i = single.size() - 1; i >= 0; i--) {
                left.addFirst(single.get(i));
            }
            return;
        }
        fail(block, failure, Optional.of(block.request()));
    }

    /** Tells if a failure says that the unit does not answer. */
    private static boolean saysSilent(ModbusException failure) {
        return failure instanceof ModbusTimeoutException || failure instanceof ModbusExceptionResponse response
                && (response.exceptionCode().equals(ExceptionCode.GATEWAY_PATH_UNAVAILABLE)
                || response.exceptionCode().equals(ExceptionCode.GATEWAY_TARGET_DEVICE_FAILED_TO_RESPOND));
    }

    private void notAttempted(Block block, ModbusException why) {
        ModbusConnectionException failure = new ModbusConnectionException(
                "not attempted: an earlier request of the plan failed: " + why.getMessage(), Delivery.NOT_SENT);
        failure.initCause(why);
        fail(block, failure, Optional.empty());
    }

    private void fail(Block block, ModbusException failure, Optional<ReadRequest> asked) {
        Instant now = Instant.now();
        for (Block.Item item : block.points()) {
            give(item, new Sample(item.point(), now, Optional.empty(), Optional.of(failure), Optional.empty(), asked));
        }
    }

    private void give(Block.Item item, Sample sample) {
        samples[item.index()] = sample;
        each.accept(sample);
    }
}
