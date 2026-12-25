package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.DataBytes;
import com.monindo.protocol.modbus.Delivery;
import com.monindo.protocol.modbus.ModbusException;
import com.monindo.protocol.modbus.ModbusTimeoutException;
import com.monindo.protocol.modbus.Received;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.ModbusRequest;
import com.monindo.protocol.modbus.codec.ModbusResponse;
import com.monindo.protocol.modbus.codec.PduCodec;
import java.time.Duration;
import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/** A request that the application waits for. It ends exactly once. */
final class Pending<T> {

    /**
     * The read that follows a confirmed write, before any other request of the client.
     *
     * @param request the read
     * @param map     gives the result of the stage from the answer of the read
     * @param failure gives the failure of the stage from a failure of the read
     */
    record ReadBack<T>(ModbusRequest request, Function<ModbusResponse, T> map,
            UnaryOperator<ModbusException> failure) {
    }

    final UnitId unit;
    final Limits limits;
    final Owner owner;
    volatile ModbusRequest request;
    private volatile DataBytes pdu;
    volatile Function<ModbusResponse, T> map;
    final CompletableFuture<T> result = new CompletableFuture<>();
    final AtomicBoolean done = new AtomicBoolean();
    /** What the transport frees when this attempt ends. */
    private final AtomicReference<Runnable> release = new AtomicReference<>();
    volatile long deadline;
    /** The number of the current attempt: 0 for the first, one more for each retry and for the read-back. */
    final AtomicInteger attempt = new AtomicInteger();
    final AtomicInteger retriesLeft = new AtomicInteger();
    private final ReadBack<T> readBack;
    /** Open when nothing has to follow this write any more: it ended, or its read-back is first in the queue. */
    private final CountDownLatch followed = new CountDownLatch(1);

    // Guarded by this. Nothing here blocks.
    private ScheduledFuture<?> timer;
    private boolean verifying;
    private boolean sent;
    /** No attempt up to this number can be sent any more. */
    private int stopped = -1;
    private String limit = "";
    private final Set<Received> received = EnumSet.noneOf(Received.class);
    /** What the line brought since the current attempt was sent. It changes until the attempt ends. */
    private Set<Received> onLine = Set.of();
    private String discarded;
    private ClientTolerance tolerance;

    Pending(UnitId unit, ModbusRequest request, Function<ModbusResponse, T> map, Limits limits, Owner owner,
            ReadBack<T> readBack) {
        this.unit = unit;
        this.request = request;
        this.pdu = DataBytes.of(PduCodec.encode(request));
        this.map = map;
        this.limits = limits;
        this.owner = owner;
        this.readBack = readBack;
    }

    /** The bytes of the request, as they go in a frame. */
    byte[] pdu() {
        return pdu.toByteArray();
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

        /**
         * Asks to send this attempt, just before its first byte. An attempt that failed before is never sent, so its
         * failure can say so.
         *
         * @return {@code false} if it must not be sent
         */
        boolean claim() {
            return pending.claim(this);
        }

        /**
         * Forbids to send this attempt from now on.
         *
         * @return {@link Delivery#NOT_SENT} if no attempt of the request was sent, or {@link Delivery#UNKNOWN}
         */
        Delivery stop() {
            return pending.stop(number);
        }

        /** Starts the time limit of this attempt, in place of the earlier one. */
        void timer(ScheduledFuture<?> next) {
            pending.timer(this, next);
        }
    }

    private synchronized boolean claim(Attempt asked) {
        if (asked.number() <= stopped || !asked.isCurrent()) {
            return false;
        }
        sent = true;
        return true;
    }

    private synchronized Delivery stop(int number) {
        stopped = Math.max(stopped, number);
        return sent ? Delivery.UNKNOWN : Delivery.NOT_SENT;
    }

    private synchronized void timer(Attempt started, ScheduledFuture<?> next) {
        if (started.isCurrent()) {
            cancelTimer();
            timer = next;
        } else {
            next.cancel(false);
        }
    }

    Attempt current() {
        return new Attempt(this, attempt.get());
    }

    synchronized void cancelTimer() {
        if (timer != null) {
            timer.cancel(false);
            timer = null;
        }
    }

    long remainingNanos() {
        return deadline - System.nanoTime();
    }

    /** Sets the time limit that a time-out names from now on. */
    synchronized void limit(Duration time, String from) {
        this.limit = time.toMillis() + " ms" + from;
    }

    /** Keeps what the client discarded while this request waited. The time-out tells it. */
    synchronized void discarded(Received what, String detail, ClientTolerance accepting) {
        received.add(what);
        discarded = detail;
        tolerance = accepting;
    }

    /** Keeps that a frame of another unit arrived. */
    synchronized void otherUnit() {
        received.add(Received.OTHER_UNIT);
    }

    /** Replaces what the line brought for the current attempt. */
    synchronized void onLine(Set<Received> now) {
        onLine = now;
    }

    /** The attempt on the line ended: what it brought stays. */
    synchronized void lineEnded() {
        received.addAll(onLine);
        onLine = Set.of();
    }

    synchronized ModbusTimeoutException timeout(Delivery delivery) {
        lineEnded();
        StringBuilder text = new StringBuilder("no answer within ").append(limit);
        if (delivery == Delivery.NOT_SENT) {
            text.append("; the request was not sent");
        }
        if (discarded != null) {
            text.append("; a response was discarded: ").append(discarded);
        }
        String separator = "; the line brought ";
        for (Received what : received) {
            String words = switch (what) {
                case INVALID_BYTES -> "bytes that are not a valid frame";
                case WRONG_CHECK -> "a frame with a wrong check";
                case OTHER_UNIT -> "a frame from another unit";
                case WRONG_PROTOCOL_ID -> null;
            };
            if (words != null) {
                text.append(separator).append(words);
                separator = " and ";
            }
        }
        return new ModbusTimeoutException(text.toString(), delivery, received,
                tolerance == null ? null : tolerance.name());
    }

    boolean hasReadBack() {
        return readBack != null;
    }

    /**
     * Changes this write, which the device confirmed, into its read-back.
     *
     * @return {@code false} if there is none, if it started before, or if the request ended
     */
    synchronized boolean startReadBack(Attempt write) {
        if (readBack == null || verifying || done.get()
                || !attempt.compareAndSet(write.number(), write.number() + 1)) {
            return false;
        }
        verifying = true;
        sent = false;
        received.clear();
        onLine = Set.of();
        request = readBack.request();
        pdu = DataBytes.of(PduCodec.encode(request));
        map = readBack.map();
        return true;
    }

    /** The failure that the application gets: a failure of the read-back says that the write was confirmed. */
    synchronized ModbusException shown(ModbusException failure) {
        return verifying ? readBack.failure().apply(failure) : failure;
    }

    void followed() {
        followed.countDown();
    }

    /** Waits until this write ended, or until its read-back is first in the queue. */
    void awaitFollowed() throws InterruptedException {
        followed.await();
    }
}
