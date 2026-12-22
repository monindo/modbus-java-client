package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.RtuDecoder;
import com.monindo.protocol.modbus.codec.SerialFrame;
import com.monindo.protocol.modbus.serial.SerialChannel;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import com.monindo.protocol.modbus.transport.SerialLink;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * A master on a serial line: one transaction at a time, on one thread.
 *
 * <p>A serial frame has no transaction id: a late reply looks like the answer of the next request to the same device.
 * So after a request without a valid reply, the input is discarded for a while before the next request to that device.
 * Requests to other devices do not wait: their replies carry another address. The channel stays open, because a
 * gateway sends a late reply to whatever connection is open.
 */
final class SerialClientLink implements Link {

    private final Core core;
    private final Supplier<? extends SerialChannel> channels;
    private final SerialMode mode;
    private final SerialSettings settings;
    private final Duration silence;
    private final Duration asciiGap;
    private final Duration turnaround;
    private final boolean autoReconnect;
    private final BlockingQueue<Pending.Attempt> queue = new LinkedBlockingQueue<>();
    private final ReentrantLock lock = new ReentrantLock();
    private volatile Line line;
    private volatile boolean closed;
    private boolean connectedBefore;
    private Thread worker;
    /** For each device that did not give a valid reply: until when one can still come. Only the worker uses it. */
    private final Map<UnitId, Long> unsettled = new HashMap<>();

    private record Line(SerialChannel channel, SerialLink link) {
    }

    SerialClientLink(Core core, Supplier<? extends SerialChannel> channels, SerialMode mode, SerialSettings settings,
            Duration silence, Duration asciiGap, Duration turnaround, boolean autoReconnect) {
        this.core = core;
        this.channels = channels;
        this.mode = mode;
        this.settings = settings;
        this.silence = silence;
        this.asciiGap = asciiGap;
        this.turnaround = turnaround;
        this.autoReconnect = autoReconnect;
    }

    @Override
    public void connect() throws IOException {
        lock.lock();
        try {
            if (line == null) {
                open();
            }
            if (worker == null) {
                worker = Thread.ofVirtual().name("modbus-client-serial").start(this::run);
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void submit(Pending<?> pending) {
        queue.add(pending.current());
        if (closed) {
            drain();
        }
    }

    @Override
    public boolean isConnected() {
        return line != null;
    }

    @Override
    public void timedOut(Pending<?> pending) {
        queue.removeIf(a -> a.pending() == pending);
    }

    @Override
    public void abandon(Pending<?> pending) {
        queue.removeIf(a -> a.pending() == pending);
    }

    @Override
    public void close() {
        closed = true;
        drop();
        Thread thread = worker;
        if (thread != null) {
            thread.interrupt();
        }
        drain();
    }

    private void drain() {
        for (Pending.Attempt a = queue.poll(); a != null; a = queue.poll()) {
            core.fail(a, new ModbusConnectionException("the client is closed"));
        }
    }

    private Line open() throws IOException {
        if (closed) {
            throw new IOException("closed");
        }
        SerialChannel channel = channels.get();
        try {
            channel.open(settings);
        } catch (IOException e) {
            closeQuietly(channel);
            throw e;
        }
        Line opened = new Line(channel, new SerialLink(channel, mode, settings, RtuDecoder.Direction.RESPONSE,
                silence, asciiGap, core.events));
        line = opened;
        if (closed) {
            drop();
            throw new IOException("closed");
        }
        core.events.emit(connectedBefore ? DiagnosticEvent.Type.RECONNECTED : DiagnosticEvent.Type.CONNECTED,
                "serial", "line open");
        connectedBefore = true;
        return opened;
    }

    private void drop() {
        Line old = line;
        line = null;
        if (old != null) {
            closeQuietly(old.channel());
            core.events.emit(DiagnosticEvent.Type.DISCONNECTED, "serial", "line closed");
        }
    }

    private void run() {
        try {
            while (!closed) {
                Pending.Attempt attempt = queue.take();
                if (attempt.isCurrent()) {
                    exchange(attempt);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            drain();
        }
    }

    /** Discards input until the late reply of a device had its time to come. */
    private void settle(Line used, long until) throws IOException {
        // At least a short look, for a reply that is already here.
        long end = Math.max(until, System.nanoTime() + 1_000_000);
        byte[] sink = new byte[256];
        for (long left = end - System.nanoTime(); !closed && left > 0; left = end - System.nanoTime()) {
            if (used.channel().read(sink, 0, sink.length, Duration.ofNanos(Math.max(1_000_000, left))) > 0) {
                core.events.emit(DiagnosticEvent.Type.UNEXPECTED_REPLY, "serial", "late reply discarded");
            }
        }
    }

    /** Half the request time limit, so that a request that waits keeps time to be sent. */
    private long settleNanos() {
        return Math.min(core.requestTimeout().toNanos() / 2, 1_000_000_000L);
    }

    private void exchange(Pending.Attempt attempt) throws InterruptedException {
        Pending<?> pending = attempt.pending();
        boolean sent = false;
        boolean answered = false;
        try {
            Line used;
            lock.lock();
            try {
                used = line;
                if (used == null) {
                    if (!autoReconnect) {
                        throw new IOException("not connected");
                    }
                    used = open();
                }
            } finally {
                lock.unlock();
            }
            Long until = unsettled.remove(pending.unit);
            if (until != null) {
                settle(used, until);
                if (!attempt.isCurrent()) {
                    return;
                }
            }
            used.link().flush();
            sent = true;
            used.link().send(pending.unit, pending.pdu);
            if (pending.unit.equals(UnitId.BROADCAST)) {
                // Nobody answers a broadcast: give the slaves time before the next request.
                TimeUnit.NANOSECONDS.sleep(turnaround.toNanos());
                answered = true;
                core.broadcastSent(pending);
                return;
            }
            while (!closed && attempt.isCurrent() && pending.remainingNanos() > 0) {
                for (SerialFrame frame : used.link().poll(Duration.ofNanos(
                        Math.min(pending.remainingNanos(), 100_000_000L)))) {
                    if (!frame.address().equals(pending.unit)) {
                        core.events.emit(DiagnosticEvent.Type.UNEXPECTED_REPLY, "serial", "reply from another slave");
                    } else {
                        answered = core.answered(pending, frame.pdu().toByteArray());
                        return;
                    }
                }
            }
        } catch (IOException e) {
            if (!closed) {
                drop();
            }
            ModbusConnectionException failure = new ModbusConnectionException("the serial line failed");
            failure.initCause(e);
            core.fail(attempt, failure);
        } finally {
            if (sent && !answered) {
                unsettled.put(pending.unit, System.nanoTime() + settleNanos());
            }
        }
    }

    private static void closeQuietly(SerialChannel channel) {
        try {
            channel.close();
        } catch (IOException e) {
            System.getLogger(SerialClientLink.class.getName()).log(System.Logger.Level.DEBUG, "close failed", e);
        }
    }
}
