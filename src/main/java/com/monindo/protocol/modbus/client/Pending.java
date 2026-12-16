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
        // Two retries can race and send a read twice: what the first attempt holds is freed, never lost.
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

    long remainingNanos() {
        return deadline - System.nanoTime();
    }
}
