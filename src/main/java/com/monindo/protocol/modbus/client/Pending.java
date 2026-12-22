package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.ModbusRequest;
import com.monindo.protocol.modbus.codec.ModbusResponse;
import com.monindo.protocol.modbus.codec.PduCodec;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/** A request that the application waits for. It ends exactly once. */
final class Pending<T> {

    final UnitId unit;
    final ModbusRequest request;
    final byte[] pdu;
    final CompletableFuture<T> result = new CompletableFuture<>();
    final Function<ModbusResponse, T> map;
    final AtomicBoolean done = new AtomicBoolean();
    /** What the transport frees when this attempt ends. */
    private final AtomicReference<Runnable> release = new AtomicReference<>();
    volatile long deadline;
    /** The number of the current attempt: 0 for the first, one more for each retry. */
    final AtomicInteger attempt = new AtomicInteger();
    final AtomicInteger retriesLeft = new AtomicInteger();
    volatile ScheduledFuture<?> timer;
    /** Why a response to this request was discarded. The time-out message gives it. */
    volatile String discarded;

    Pending(UnitId unit, ModbusRequest request, Function<ModbusResponse, T> map) {
        this.unit = unit;
        this.request = request;
        this.pdu = PduCodec.encode(request);
        this.map = map;
    }

    void onRelease(Runnable action) {
        // What an earlier attempt still holds is freed, never lost.
        Runnable earlier = release.getAndSet(action);
        if (earlier != null) {
            earlier.run();
        }
        if (done.get()) {
            release();
        }
    }

    /** Frees what the current attempt holds. Safe to call more than once. */
    void release() {
        Runnable action = release.getAndSet(null);
        if (action != null) {
            action.run();
        }
    }

    /** One transmission of this request, as a link holds it. A retry makes the earlier one stale. */
    record Attempt(Pending<?> pending, int number) {

        boolean isCurrent() {
            return !pending.done.get() && pending.attempt.get() == number;
        }
    }

    Attempt current() {
        return new Attempt(this, attempt.get());
    }

    long remainingNanos() {
        return deadline - System.nanoTime();
    }
}
