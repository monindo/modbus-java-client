package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.DiagnosticEvent;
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
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingDeque;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * A master on a serial line: one transaction at a time, on one thread.
 *
 * <p>A serial frame has no transaction id: a late reply looks like the answer of the next request to the same device.
 * So after a request without a valid reply, the input is discarded for a while before the next request to that device.
 * Requests to other devices do not wait: their replies carry another address. The channel stays open, because a
 * gateway sends a late reply to whatever connection is open.
 *
 * <p>A channel can block in native code. A virtual thread that does so holds a processor core that all the virtual
 * threads of the process share. So the worker is a platform thread, it also opens the channel, and a virtual thread that
 * closes the client hands the close of the channel to a platform thread.
 */
final class SerialClientLink implements Link {

    /** What applies to the whole line. */
    record Settings(SerialMode mode, SerialSettings line, Duration silence, Duration asciiGap, Duration turnaround,
            Duration beforeRequest, boolean echo, boolean autoReconnect) {
    }

    private final Core core;
    private final Supplier<? extends SerialChannel> channels;
    private final Settings settings;
    private final BlockingDeque<Work> queue = new LinkedBlockingDeque<>();
    private final AtomicReference<Line> line = new AtomicReference<>();
    private final Thread worker;
    private final Object starting = new Object();
    /** If the worker runs or ran. Guarded by {@code starting}. */
    private boolean started;
    /** Done when the worker ended, and the channel is closed. */
    private final CompletableFuture<Void> ended = new CompletableFuture<>();
    private volatile boolean closed;
    private boolean connectedBefore;
    /** For each device that did not give a valid reply: until when one can still come. Only the worker uses it. */
    private final Map<UnitId, Long> unsettled = new HashMap<>();

    private record Line(SerialChannel channel, SerialLink link) {
    }

    /** What the worker does next: a request, or an open that a caller waits for. The other one is {@code null}. */
    private record Work(Pending.Attempt attempt, CompletableFuture<Void> opened) {
    }

    SerialClientLink(Core core, Supplier<? extends SerialChannel> channels, Settings settings) {
        this.core = core;
        this.channels = channels;
        this.settings = settings;
        this.worker = Thread.ofPlatform().daemon().name("modbus-client-serial").inheritInheritableThreadLocals(false)
                .unstarted(this::run);
    }

    @Override
    public void connect() throws IOException {
        CompletableFuture<Void> opened = new CompletableFuture<>();
        synchronized (starting) {
            if (!closed && !started) {
                started = true;
                worker.start();
            }
        }
        add(new Work(null, opened), false);
        try {
            opened.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException refused) {
                throw refused;
            }
            throw new IOException("the line did not open", e.getCause());
        }
    }

    @Override
    public void submit(Pending<?> pending) {
        add(new Work(pending.current(), null), false);
    }

    @Override
    public void submitFirst(Pending<?> pending) {
        add(new Work(pending.current(), null), true);
    }

    private void add(Work work, boolean first) {
        if (first) {
            queue.addFirst(work);
        } else {
            queue.add(work);
        }
        if (closed) {
            drain();
        }
    }

    @Override
    public boolean isConnected() {
        return line.get() != null;
    }

    @Override
    public void timedOut(Pending<?> pending) {
        forget(pending);
    }

    @Override
    public void abandon(Pending<?> pending) {
        forget(pending);
    }

    private void forget(Pending<?> pending) {
        queue.removeIf(work -> work.attempt() != null && work.attempt().pending() == pending);
    }

    @Override
    public void close() {
        closed = true;
        // The close of the channel ends a read that waits.
        if (Thread.currentThread().isVirtual()) {
            Thread closer = Thread.ofPlatform().daemon().name("modbus-client-serial-close").start(this::drop);
            try {
                closer.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        } else {
            drop();
        }
        synchronized (starting) {
            if (started) {
                worker.interrupt();
            } else {
                ended.complete(null);
            }
        }
        drain();
    }

    /** Completes after {@link #close()}, when nothing of this link uses the channel any more. */
    CompletableFuture<Void> ended() {
        return ended;
    }

    private void drain() {
        for (Work work = queue.poll(); work != null; work = queue.poll()) {
            if (work.attempt() == null) {
                work.opened().completeExceptionally(new IOException("closed"));
            } else {
                core.lost(work.attempt(), "the client is closed", null);
            }
        }
    }

    /** Gives the line, and opens it if it is not open. Only the worker calls it. */
    private Line open() throws IOException {
        Line used = line.get();
        if (used != null) {
            return used;
        }
        if (closed) {
            throw new IOException("closed");
        }
        SerialChannel channel = newChannel();
        Line opened = new Line(channel, new SerialLink(channel, settings.mode(), settings.line(),
                RtuDecoder.Direction.RESPONSE, settings.silence(), settings.asciiGap(), settings.beforeRequest(),
                settings.echo(), core.events));
        line.set(opened);
        if (closed) {
            drop();
            throw new IOException("closed");
        }
        core.events.emit(connectedBefore ? DiagnosticEvent.Type.RECONNECTED : DiagnosticEvent.Type.CONNECTED,
                "serial", "line open");
        connectedBefore = true;
        return opened;
    }

    private SerialChannel newChannel() throws IOException {
        SerialChannel channel = null;
        try {
            channel = channels.get();
            channel.open(settings.line());
            return channel;
        } catch (IOException | RuntimeException | LinkageError e) {
            if (channel != null) {
                closeQuietly(channel);
            }
            if (e instanceof LinkageError) {
                // A native library that does not load must not end the only thread of the line.
                throw new IOException("the serial library did not load", e);
            }
            throw e;
        }
    }

    private void drop() {
        Line old = line.getAndSet(null);
        if (old != null) {
            closeQuietly(old.channel());
            core.events.emit(DiagnosticEvent.Type.DISCONNECTED, "serial", "line closed");
        }
    }

    private void run() {
        try {
            while (!closed) {
                Work work = queue.take();
                if (work.attempt() == null) {
                    open(work.opened());
                } else if (work.attempt().isCurrent()) {
                    exchange(work.attempt());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            drain();
            drop();
            ended.complete(null);
        }
    }

    private void open(CompletableFuture<Void> opened) {
        try {
            open();
            opened.complete(null);
        } catch (IOException | RuntimeException e) {
            opened.completeExceptionally(e);
        }
    }

    /** Discards input until the late reply of a device had its time to come. */
    private void settle(Line used, UnitId unit, long until) throws IOException {
        // At least a short look, for a reply that is already here.
        long end = Math.max(until, System.nanoTime() + 1_000_000);
        byte[] sink = new byte[256];
        for (long left = end - System.nanoTime(); !closed && left > 0; left = end - System.nanoTime()) {
            if (used.channel().read(sink, 0, sink.length, Duration.ofNanos(Math.max(1_000_000, left))) > 0) {
                core.events.emit(DiagnosticEvent.Type.UNEXPECTED_REPLY, unit, "serial", "late reply discarded");
            }
        }
    }

    /** Half the time that the unit has to answer, so that a request that waits keeps time to be sent. */
    private static long settleNanos(Limits limits) {
        return Math.min(limits.answerTime().toNanos() / 2, 1_000_000_000L);
    }

    private void exchange(Pending.Attempt attempt) throws InterruptedException {
        Pending<?> pending = attempt.pending();
        boolean sent = false;
        boolean answered = false;
        try {
            if (line.get() == null && !settings.autoReconnect()) {
                throw new IOException("not connected");
            }
            Line used = open();
            Long until = unsettled.remove(pending.unit);
            if (until != null) {
                settle(used, pending.unit, until);
            }
            used.link().awaitSilence();
            used.link().flush();
            if (!attempt.claim()) {
                // It ended while the line opened or settled. The application has its failure: do not send it now.
                return;
            }
            sent = true;
            used.link().awaiting(pending.unit);
            used.link().write(pending.unit, pending.pdu());
            core.sent(attempt);
            if (pending.unit.equals(UnitId.BROADCAST)) {
                // Nobody answers a broadcast: give the slaves time before the next request.
                TimeUnit.NANOSECONDS.sleep(settings.turnaround().toNanos());
                answered = true;
                core.broadcastSent(pending);
                return;
            }
            answered = awaitReply(used.link(), attempt);
        } catch (IOException | RuntimeException e) {
            // An unchecked exception of a channel must not end the only thread of the line.
            if (!closed) {
                drop();
            }
            pending.lineEnded();
            core.lost(attempt, "the serial line failed", e);
        } finally {
            if (sent && !answered) {
                unsettled.put(pending.unit, System.nanoTime() + settleNanos(pending.limits));
            }
        }
    }

    /**
     * Waits for the reply of the unit. A bad frame does not end the wait: a valid reply can follow.
     *
     * @return {@code true} if a valid reply arrived
     */
    private boolean awaitReply(SerialLink link, Pending.Attempt attempt) throws IOException {
        Pending<?> pending = attempt.pending();
        while (!closed && attempt.isCurrent() && pending.remainingNanos() > 0) {
            List<SerialFrame> frames = link.poll(Duration.ofNanos(Math.min(pending.remainingNanos(), 100_000_000L)));
            if (attempt.isCurrent()) {
                pending.onLine(link.received());
            }
            for (SerialFrame frame : frames) {
                if (frame.address().equals(pending.unit)) {
                    return core.answered(pending, frame.pdu().toByteArray());
                }
                pending.otherUnit();
                core.events.emit(DiagnosticEvent.Type.UNEXPECTED_REPLY, pending.unit, "serial",
                        "reply from another slave");
            }
        }
        return false;
    }

    private static void closeQuietly(SerialChannel channel) {
        try {
            channel.close();
        } catch (IOException e) {
            System.getLogger(SerialClientLink.class.getName()).log(System.Logger.Level.DEBUG, "close failed", e);
        }
    }
}
