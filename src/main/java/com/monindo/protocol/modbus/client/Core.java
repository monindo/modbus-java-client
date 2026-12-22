package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.DecodeException;
import com.monindo.protocol.modbus.DeviceIdentification;
import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.ExceptionCode;
import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.ModbusException;
import com.monindo.protocol.modbus.ModbusExceptionResponse;
import com.monindo.protocol.modbus.ModbusOverloadException;
import com.monindo.protocol.modbus.ModbusProtocolException;
import com.monindo.protocol.modbus.ModbusTimeoutException;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.ModbusRequest;
import com.monindo.protocol.modbus.codec.ModbusResponse;
import com.monindo.protocol.modbus.codec.Padding;
import com.monindo.protocol.modbus.codec.PduCodec;
import com.monindo.protocol.modbus.transport.AnomalyReports;
import com.monindo.protocol.modbus.transport.Events;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Function;

/** The life of requests: bounds, time limits, retries of reads and completion on the callback executor. */
final class Core {

    /** Callbacks that can be unfinished on top of the pending limit. */
    private static final int CALLBACK_HEADROOM = 16;

    final Events events;
    final Set<ClientTolerance> tolerances;
    private final int maxUnfinished;
    private final AtomicInteger unfinished = new AtomicInteger();
    private final Semaphore slots;
    private final Duration requestTimeout;
    private final int readRetries;
    private final ScheduledExecutorService scheduler;
    private final Executor callbacks;
    private final Set<Pending<?>> live = ConcurrentHashMap.newKeySet();
    /** For anomaly reports: {@code tcp}, {@code tls}, {@code rtu} or {@code ascii}. */
    private final String transport;
    /** For anomaly reports: the peer, with a documentation address in place of the real one. */
    private final String address;
    /** For anomaly reports: the basic device identification that the application read, by unit id. */
    private final AtomicReferenceArray<AnomalyReports.PeerIdentity> identities = new AtomicReferenceArray<>(256);
    private volatile Link link;
    private volatile boolean closed;

    Core(Events events, int maxPending, Duration requestTimeout, int readRetries, ScheduledExecutorService scheduler,
            Executor callbacks, Set<ClientTolerance> tolerances, String transport, String address) {
        this.tolerances = tolerances;
        this.transport = transport;
        this.address = address;
        events.anomalyIdentities(identities::get);
        this.events = events;
        this.slots = new Semaphore(maxPending);
        this.maxUnfinished = maxPending + CALLBACK_HEADROOM;
        this.requestTimeout = requestTimeout;
        this.readRetries = readRetries;
        this.scheduler = scheduler;
        this.callbacks = callbacks;
    }

    Duration requestTimeout() {
        return requestTimeout;
    }

    void link(Link link) {
        this.link = link;
    }

    <T> CompletableFuture<T> submit(UnitId unit, ModbusRequest request, Function<ModbusResponse, T> map) {
        Pending<T> pending = new Pending<>(unit, request, map);
        if (closed) {
            return CompletableFuture.failedFuture(new ModbusConnectionException("the client is closed"));
        }
        if (unfinished.get() >= maxUnfinished) {
            events.emit(DiagnosticEvent.Type.OVERLOAD, "", "too many callbacks did not return");
            return CompletableFuture.failedFuture(new ModbusOverloadException("too many callbacks did not return"));
        }
        if (!slots.tryAcquire()) {
            events.emit(DiagnosticEvent.Type.OVERLOAD, "", "too many pending requests [builder: maxPendingRequests]");
            return CompletableFuture.failedFuture(new ModbusOverloadException("too many pending requests"));
        }
        live.add(pending);
        pending.retriesLeft.set(isRead(request) ? readRetries : 0);
        pending.result.whenComplete((value, failure) -> {
            // Only a cancellation by the application reaches this before the request is done.
            if (pending.done.compareAndSet(false, true)) {
                link.abandon(pending);
                cleanUp(pending);
                slots.release();
            }
        });
        events.request();
        start(pending);
        if (closed) {
            fail(pending, new ModbusConnectionException("the client is closed"));
        }
        return pending.result;
    }

    private void start(Pending<?> pending) {
        pending.deadline = System.nanoTime() + requestTimeout.toNanos();
        Pending.Attempt attempt = pending.current();
        try {
            pending.timer = scheduler.schedule(() -> expire(attempt), requestTimeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException e) {
            fail(pending, new ModbusConnectionException("the scheduler does not take tasks"));
            return;
        }
        link.submit(pending);
    }

    private void expire(Pending.Attempt attempt) {
        Pending<?> pending = attempt.pending();
        if (attempt.isCurrent()) {
            events.emit(DiagnosticEvent.Type.TIMEOUT, "", "no answer to function "
                    + pending.request.functionCode().value());
            link.timedOut(pending);
            String cause = pending.discarded;
            fail(attempt, new ModbusTimeoutException("no answer within " + requestTimeout.toMillis() + " ms"
                    + (cause == null ? "" : "; a response was discarded: " + cause)));
        }
    }

    /**
     * Handles the PDU that answers a request.
     *
     * @return {@code true} if it is a valid answer of this request, an exception response included
     */
    <T> boolean answered(Pending<T> pending, byte[] pdu) {
        try {
            byte[] used = pdu;
            byte[] trimmed = Padding.trimResponse(pdu);
            if (trimmed.length < pdu.length && tolerances.contains(ClientTolerance.TRAILING_BYTES)) {
                events.tolerated("", "bytes after the end of the response", ClientTolerance.TRAILING_BYTES);
                used = trimmed;
            }
            byte[] decoded = used;
            Replies.Verdict verdict = Replies.check(pending.request, events.decoding(
                    () -> PduCodec.decodeResponse(decoded, pending.request.functionCode()), "",
                    e -> evidence(AnomalyReports.Stage.PDU, pending, null, AnomalyReports.libraryFrames(e),
                            response(pdu))), tolerances);
            if (verdict.response() == null) {
                String detail = events.anomaly(DiagnosticEvent.Type.UNEXPECTED_REPLY, "",
                        fault(verdict.tolerance()) + " (function " + pending.request.functionCode().value() + ")",
                        verdict.tolerance(), () -> evidence(AnomalyReports.Stage.EXCHANGE, pending, null, List.of(),
                                response(pdu)));
                fail(pending, new ModbusProtocolException(detail + " " + Events.hint(verdict.tolerance())));
                return false;
            }
            if (verdict.response() instanceof ModbusResponse.ReadDeviceIdentification read) {
                remember(pending.unit, read.identification());
            }
            if (verdict.tolerance() != null) {
                events.tolerated("", "response to function " + pending.request.functionCode().value(),
                        verdict.tolerance());
            }
            T value = pending.map.apply(verdict.response());
            if (end(pending)) {
                events.success();
                complete(() -> pending.result.complete(value));
            }
            return true;
        } catch (ModbusExceptionResponse e) {
            events.exception(e.exceptionCode().value());
            fail(pending, e);
            return true;
        } catch (DecodeException e) {
            if (paddingIsTheFault(pending, pdu)) {
                String detail = events.anomaly(DiagnosticEvent.Type.MALFORMED_FRAME, "",
                        "bytes after the end of the response", ClientTolerance.TRAILING_BYTES,
                        () -> evidence(AnomalyReports.Stage.PDU, pending, DecodeException.Reason.TRAILING_BYTES,
                                List.of(), response(pdu)));
                fail(pending, DecodeException.of(e.reason(), detail + " "
                        + Events.hint(ClientTolerance.TRAILING_BYTES), pdu));
            } else {
                String detail = events.anomaly(DiagnosticEvent.Type.MALFORMED_FRAME, "", e.getMessage(), null,
                        () -> evidence(AnomalyReports.Stage.PDU, pending, e.reason(), List.of(), response(pdu)));
                fail(pending, withReport(e, detail, pdu));
            }
            return false;
        } catch (ModbusProtocolException e) {
            String detail = events.anomaly(DiagnosticEvent.Type.UNEXPECTED_REPLY, "", e.getMessage(), null,
                    () -> evidence(AnomalyReports.Stage.EXCHANGE, pending, null, List.of(), response(pdu)));
            fail(pending, detail.equals(e.getMessage()) ? e : new ModbusProtocolException(detail));
            return false;
        }
    }

    /** A received PDU, as a frame of an anomaly report. */
    private static AnomalyReports.Frame response(byte[] pdu) {
        return new AnomalyReports.Frame(true, false, pdu);
    }

    /**
     * The evidence of an anomaly in the answer to a request: the request that the client sent, then the frame that
     * it received.
     *
     * @param pending the request, or {@code null} when the frame matches none
     */
    AnomalyReports.Evidence evidence(AnomalyReports.Stage stage, Pending<?> pending, DecodeException.Reason reason,
            List<String> stack, AnomalyReports.Frame received) {
        return pending == null
                ? new AnomalyReports.Evidence(stage, transport, address, -1, reason, stack, List.of(received))
                : new AnomalyReports.Evidence(stage, transport, address, pending.unit.value(), reason, stack,
                        List.of(new AnomalyReports.Frame(false, false, pending.pdu), received));
    }

    /** The same decode failure, with the report id that {@code detail} adds to its message. */
    private static DecodeException withReport(DecodeException e, String detail, byte[] pdu) {
        String message = e.getMessage();
        if (detail.equals(message)) {
            return e;
        }
        // What the anomaly report added goes after the description, not after the input bytes.
        return DecodeException.forRequest(e.reason(), e.exceptionCode().map(ExceptionCode::value).orElse(0),
                e.detail() + detail.substring(message.length()), pdu);
    }

    /** Keeps the basic device identification of a unit for anomaly reports, when they are on. */
    private void remember(UnitId unit, DeviceIdentification identification) {
        if (!events.anomalyReportsOn()) {
            return;
        }
        String[] texts = new String[3];
        for (DeviceIdentification.DeviceObject object : identification.objects()) {
            if (object.id() < texts.length) {
                byte[] value = object.value().toByteArray();
                texts[object.id()] = new String(value, 0, Math.min(value.length, 64), StandardCharsets.ISO_8859_1);
            }
        }
        AnomalyReports.PeerIdentity read = new AnomalyReports.PeerIdentity(texts[0], texts[1], texts[2]);
        identities.accumulateAndGet(unit.value(), read, (old, now) -> old == null ? now : old.merge(now));
    }

    /** What is wrong with a response that a tolerance accepts, in words. */
    private static String fault(ClientTolerance tolerance) {
        return switch (tolerance) {
            case WRITE_ECHO_MISMATCH -> "the write confirmation has another value than the request";
            case EXTRA_DATA -> "more data than the request asked for";
            case UNIT_ID_MISMATCH, PROTOCOL_ID, TRAILING_BYTES -> "the response does not agree with the request";
        };
    }

    private boolean paddingIsTheFault(Pending<?> pending, byte[] pdu) {
        byte[] trimmed = Padding.trimResponse(pdu);
        if (trimmed.length == pdu.length || tolerances.contains(ClientTolerance.TRAILING_BYTES)) {
            return false;
        }
        try {
            PduCodec.decodeResponse(trimmed, pending.request.functionCode());
            return true;
        } catch (DecodeException stillWrong) {
            return false;
        }
    }

    /** Ends a broadcast, which has no answer. */
    <T> void broadcastSent(Pending<T> pending) {
        if (end(pending)) {
            events.success();
            complete(() -> pending.result.complete(null));
        }
    }

    /** Ends a request with a failure, or sends a read again. */
    void fail(Pending<?> pending, ModbusException failure) {
        fail(pending.current(), failure);
    }

    /**
     * Ends an attempt with a failure: a read with retries left goes again, another request fails. A time-out or a lost
     * connection of an attempt that is no longer current changes nothing.
     */
    void fail(Pending.Attempt attempt, ModbusException failure) {
        Pending<?> pending = attempt.pending();
        boolean transport = failure instanceof ModbusTimeoutException || failure instanceof ModbusConnectionException;
        if (transport && !closed && pending.attempt.get() != attempt.number()) {
            return;
        }
        if (transport && !closed && !pending.done.get() && pending.retriesLeft.get() > 0) {
            // Only one of two failures of the same attempt sends the request again.
            if (!pending.attempt.compareAndSet(attempt.number(), attempt.number() + 1)) {
                return;
            }
            pending.retriesLeft.decrementAndGet();
            events.emit(DiagnosticEvent.Type.RETRY, "", "read sent again");
            cleanUp(pending);
            live.add(pending);
            start(pending);
            return;
        }
        if (end(pending)) {
            complete(() -> pending.result.completeExceptionally(failure));
        }
    }

    private boolean end(Pending<?> pending) {
        if (!pending.done.compareAndSet(false, true)) {
            return false;
        }
        cleanUp(pending);
        return true;
    }

    private void cleanUp(Pending<?> pending) {
        if (pending.timer != null) {
            pending.timer.cancel(false);
        }
        live.remove(pending);
        pending.release();
    }

    /**
     * The slot is free before the stage completes, so a caller that waits for a result can send the next request at
     * once. Callbacks that do not return are counted apart, so they cannot pile up without bound.
     */
    private void complete(Runnable completion) {
        unfinished.incrementAndGet();
        slots.release();
        Runnable task = () -> {
            try {
                completion.run();
            } finally {
                unfinished.decrementAndGet();
            }
        };
        try {
            callbacks.execute(task);
        } catch (RejectedExecutionException e) {
            Thread.startVirtualThread(task);
        }
    }

    boolean isClosed() {
        return closed;
    }

    void close() {
        closed = true;
        for (Pending<?> pending : live) {
            fail(pending, new ModbusConnectionException("the client is closed"));
        }
    }

    private static boolean isRead(ModbusRequest request) {
        return switch (request) {
            case ModbusRequest.ReadCoils r -> true;
            case ModbusRequest.ReadDiscreteInputs r -> true;
            case ModbusRequest.ReadHoldingRegisters r -> true;
            case ModbusRequest.ReadInputRegisters r -> true;
            case ModbusRequest.ReadFileRecord r -> true;
            case ModbusRequest.ReadFifoQueue r -> true;
            case ModbusRequest.ReadDeviceIdentification r -> true;
            case ModbusRequest.ReportServerId r -> true;
            case ModbusRequest.ReadExceptionStatus r -> true;
            default -> false;
        };
    }
}
