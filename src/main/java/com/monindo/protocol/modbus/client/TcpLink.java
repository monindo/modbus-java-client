package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.DecodeException;
import com.monindo.protocol.modbus.Delivery;
import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.ModbusProtocolException;
import com.monindo.protocol.modbus.Received;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.Mbap;
import com.monindo.protocol.modbus.tls.ModbusTls;
import com.monindo.protocol.modbus.transport.AnomalyReports;
import com.monindo.protocol.modbus.transport.Events;
import com.monindo.protocol.modbus.transport.MbapStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingDeque;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;

/**
 * Modbus TCP, with or without TLS. One thread writes and one thread of each connection reads. A request is written
 * at most once.
 */
final class TcpLink implements Link {

    private static final SecureRandom RANDOM = new SecureRandom();

    /** After this many requests in a row without answer, the connection is opened again. */
    private static final int SILENT_LIMIT = 3;

    private final Core core;
    private final String host;
    private final int port;
    private final ModbusTls tls;
    private final Duration connectTimeout;
    private final Duration receiveTimeout;
    private final Duration reconnectDelay;
    private final double jitter;
    private final AddressResolver resolver;
    private final boolean autoReconnect;
    private final ScheduledExecutorService scheduler;
    private final Semaphore window;
    private final BlockingDeque<Pending.Attempt> queue = new LinkedBlockingDeque<>();
    private final Map<Integer, Sent> waiting = new ConcurrentHashMap<>();
    private final ReentrantLock lock = new ReentrantLock();
    private final AtomicReference<Connection> current = new AtomicReference<>();
    /** Requests in a row without answer. */
    private final AtomicInteger silent = new AtomicInteger();
    /**
     * Requests that were sent and then cancelled, the oldest ones, until the peer sends something. The application
     * can always cancel before the time limit: without them, a peer that is silent would never be noticed.
     */
    private final BlockingQueue<Sent> cancelled = new ArrayBlockingQueue<>(SILENT_LIMIT);
    private volatile Pending<?> writing;
    private volatile Socket connecting;
    private volatile boolean closed;
    private Thread writer;
    private long lastFailure;
    private long retryNanos;
    private boolean failedBefore;
    private boolean connectedBefore;
    private int transaction;

    /** The socket to use, and the TCP socket below it: the same one without TLS. */
    private record Connection(Socket socket, Socket plain, OutputStream out) {
    }

    private record Sent(Pending.Attempt attempt, Connection connection) {
    }

    TcpLink(Core core, String host, int port, ModbusTls tls, Duration connectTimeout, Duration receiveTimeout,
            Duration reconnectDelay, double jitter, AddressResolver resolver, boolean autoReconnect, int maxInFlight,
            ScheduledExecutorService scheduler) {
        this.core = core;
        this.host = host;
        this.port = port;
        this.tls = tls;
        this.connectTimeout = connectTimeout;
        this.receiveTimeout = receiveTimeout;
        this.reconnectDelay = reconnectDelay;
        this.jitter = jitter;
        this.resolver = resolver;
        this.autoReconnect = autoReconnect;
        this.scheduler = scheduler;
        this.window = new Semaphore(maxInFlight);
    }

    @Override
    public void connect() throws IOException {
        lock.lock();
        try {
            if (writer == null) {
                writer = Thread.ofVirtual().name("modbus-client-writer").start(this::write);
            }
            if (current.get() == null) {
                open();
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
    public void submitFirst(Pending<?> pending) {
        queue.addFirst(pending.current());
        if (closed) {
            drain();
        }
    }

    @Override
    public boolean isConnected() {
        return current.get() != null;
    }

    @Override
    public void abandon(Pending<?> pending) {
        queue.removeIf(a -> a.pending() == pending);
        Connection connection = current.get();
        for (Sent sent : waiting.values()) {
            if (sent.attempt().pending() == pending && waiting.values().remove(sent)
                    && sent.connection() == connection && !cancelled.offer(sent)) {
                // It is full: the older ones are enough to decide.
                break;
            }
        }
        if (connection != null && (writeIsBlocked() || cancelledWithoutAnswer(connection))) {
            abort(connection, "no answer");
        }
    }

    /**
     * Counts the cancelled requests whose time limit is over now, as if they had timed out. A quick cancel alone says
     * nothing about the peer.
     *
     * @return {@code true} if there are now too many requests in a row without answer
     */
    private boolean cancelledWithoutAnswer(Connection connection) {
        boolean limit = false;
        for (Sent sent : cancelled) {
            if (sent.attempt().pending().remainingNanos() <= 0 && cancelled.remove(sent)
                    && sent.connection() == connection) {
                limit |= silent.incrementAndGet() >= SILENT_LIMIT;
            }
        }
        return limit;
    }

    /** The time limit of the request that is being written is over, also if the application cancelled it. */
    private boolean writeIsBlocked() {
        Pending<?> blocked = writing;
        return blocked != null && blocked.remainingNanos() <= 0;
    }

    /** It takes no lock that a connection attempt holds, so a time limit ends in time. */
    @Override
    public void timedOut(Pending<?> pending) {
        queue.removeIf(a -> a.pending() == pending);
        Connection connection = current.get();
        boolean stuck = writing == pending || writeIsBlocked();
        if (waiting.values().removeIf(s -> s.attempt().pending() == pending)) {
            stuck |= silent.incrementAndGet() >= SILENT_LIMIT;
        }
        if (connection != null && (cancelledWithoutAnswer(connection) || stuck)) {
            abort(connection, "no answer");
        }
    }

    @Override
    public void close() {
        closed = true;
        Socket half = connecting;
        if (half != null) {
            closeQuietly(half);
        }
        Connection connection = current.get();
        if (connection != null) {
            if (writing != null) {
                abort(connection, "closed");
            } else {
                drop(connection, "closed");
            }
        }
        Thread thread = writer;
        if (thread != null) {
            thread.interrupt();
        }
        drain();
    }

    private void drain() {
        for (Pending.Attempt a = queue.poll(); a != null; a = queue.poll()) {
            core.lost(a, "the client is closed", null);
        }
    }

    /** Opens a connection. The caller holds the lock. */
    private void open() throws IOException {
        if (closed) {
            throw new IOException("closed");
        }
        Socket socket = new Socket();
        connecting = socket;
        ScheduledFuture<?> watchdog = scheduler.schedule(() -> {
            // The timer can be the one of all clients: a close that blocks must not hold it.
            Thread.ofVirtual().name("modbus-client-watchdog").start(() -> closeQuietly(socket));
        }, connectTimeout.toMillis(), TimeUnit.MILLISECONDS);
        try {
            socket.setTcpNoDelay(true);
            socket.setKeepAlive(true);
            socket.connect(address(), Math.toIntExact(connectTimeout.toMillis()));
            Socket used = tls == null ? socket : secure(socket);
            Connection connection = new Connection(used, socket, used.getOutputStream());
            current.set(connection);
            silent.set(0);
            Thread.ofVirtual().name("modbus-client-reader").start(() -> read(connection));
            core.events.emit(connectedBefore ? DiagnosticEvent.Type.RECONNECTED : DiagnosticEvent.Type.CONNECTED,
                    peer(), "connection open");
            connectedBefore = true;
            failedBefore = false;
        } catch (IOException | RuntimeException e) {
            closeQuietly(socket);
            failedBefore = true;
            lastFailure = System.nanoTime();
            retryNanos = (long) (reconnectDelay.toNanos() * (1 + jitter * RANDOM.nextDouble()));
            if (e instanceof SSLException) {
                core.events.emit(DiagnosticEvent.Type.TLS_HANDSHAKE_FAILED, peer(), e.getClass().getSimpleName());
            }
            throw e;
        } finally {
            watchdog.cancel(false);
            connecting = null;
            if (closed) {
                closeQuietly(socket);
            }
        }
    }

    /** Asks the application for the address, if it wants to choose it. The name stays the one that TLS checks. */
    private InetSocketAddress address() throws IOException {
        if (resolver == null) {
            return new InetSocketAddress(host, port);
        }
        InetAddress address = resolver.resolve(host);
        if (address == null) {
            throw new IOException("the address resolver gave no address");
        }
        return new InetSocketAddress(address, port);
    }

    private Socket secure(Socket plain) throws IOException {
        if (!(tls.context().getSocketFactory().createSocket(plain, host, port, true) instanceof SSLSocket socket)) {
            throw new IOException("the TLS provider gave no TLS socket");
        }
        socket.setSSLParameters(tls.parameters(true));
        socket.setSoTimeout(Math.toIntExact(connectTimeout.toMillis()));
        socket.startHandshake();
        return socket;
    }

    private void write() {
        try {
            while (!closed) {
                Pending.Attempt attempt = queue.take();
                if (!attempt.isCurrent()) {
                    continue;
                }
                window.acquire();
                attempt.pending().onRelease(window::release);
                if (attempt.isCurrent()) {
                    boolean readBack = attempt.pending().hasReadBack() && attempt.number() == 0;
                    send(attempt);
                    if (readBack) {
                        // Nothing goes between a write and its read-back. The time limit of the write ends this wait.
                        attempt.pending().awaitFollowed();
                    }
                } else {
                    // It ended or went again while it waited for the window.
                    attempt.pending().release();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            drain();
        }
    }

    private void send(Pending.Attempt attempt) {
        Pending<?> pending = attempt.pending();
        Connection connection;
        Sent sent;
        int id;
        lock.lock();
        try {
            connection = current.get();
            if (connection == null) {
                if (!autoReconnect || failedBefore && System.nanoTime() - lastFailure < retryNanos) {
                    throw new IOException("not connected");
                }
                open();
                connection = current.get();
                if (connection == null) {
                    throw new IOException("connection lost while it opened");
                }
            }
            if (!attempt.isCurrent()) {
                // It ended while the connection opened. The application has its failure: do not send it now.
                return;
            }
            do {
                transaction = transaction + 1 & 0xFFFF;
            } while (waiting.containsKey(transaction));
            id = transaction;
            sent = new Sent(attempt, connection);
            waiting.put(id, sent);
        } catch (IOException | RuntimeException e) {
            // An unchecked exception must not end the only thread that writes.
            core.lost(attempt, "cannot connect to " + peer(), e);
            return;
        } finally {
            lock.unlock();
        }
        if (!attempt.claim()) {
            waiting.remove(id, sent);
            return;
        }
        try {
            writing = pending;
            connection.out().write(Mbap.encode(id, pending.unit, pending.pdu()));
            connection.out().flush();
            core.sent(attempt);
        } catch (IOException e) {
            drop(connection, "write failed");
            // The connection can have been dropped before this request was registered.
            if (waiting.remove(id, sent)) {
                core.lost(attempt, "connection lost: write failed", e);
            }
        } finally {
            writing = null;
            if (!attempt.isCurrent()) {
                // It ended before it was registered, so nothing else removes it.
                waiting.remove(id, sent);
            }
        }
    }

    private void read(Connection connection) {
        String reason = "closed by the peer";
        try {
            reason = readUnits(connection, new MbapStream(connection.socket(), Duration.ZERO, receiveTimeout));
        } catch (IOException e) {
            reason = e instanceof SSLException ? "TLS failure" : "read failed";
            if (e instanceof SSLException && !closed && current.get() == connection) {
                core.events.emit(DiagnosticEvent.Type.TLS_HANDSHAKE_FAILED, peer(), e.getClass().getSimpleName());
            }
        } finally {
            drop(connection, reason);
        }
    }

    /**
     * Reads units until the peer closes the connection.
     *
     * @return why the connection ends
     */
    private String readUnits(Connection connection, MbapStream stream) throws IOException {
        try {
            for (Mbap.Frame frame = stream.next(); frame != null; frame = stream.next()) {
                received(connection, frame);
            }
            return "closed by the peer";
        } catch (DecodeException e) {
            core.events.anomaly(DiagnosticEvent.Type.MALFORMED_FRAME, null, peer(), e.getMessage(), null,
                    () -> core.evidence(AnomalyReports.Stage.MBAP, null, e.reason(), List.of(),
                            new AnomalyReports.Frame(true, true, stream.header())));
            return "the stream is out of step";
        }
    }

    private void received(Connection connection, Mbap.Frame frame) {
        // The peer is there, also if this is the late answer of a cancelled request.
        cancelled.clear();
        if (frame.header().protocolId() != Mbap.PROTOCOL_ID) {
            Sent match = waiting.get(frame.header().transactionId());
            Pending<?> asked = match != null && match.connection() == connection ? match.attempt().pending() : null;
            UnitId unit = asked == null ? null : asked.unit;
            Limits limits = asked == null ? core.limits : asked.limits;
            if (!limits.tolerances().contains(ClientTolerance.PROTOCOL_ID)) {
                String detail = core.events.anomaly(DiagnosticEvent.Type.UNEXPECTED_REPLY, unit, peer(),
                        "protocol id is not 0", ClientTolerance.PROTOCOL_ID, () -> core.evidence(
                                AnomalyReports.Stage.MBAP, asked, null, List.of(), AnomalyReports.received(frame)));
                if (asked != null) {
                    asked.discarded(Received.WRONG_PROTOCOL_ID,
                            detail + " " + Events.hint(ClientTolerance.PROTOCOL_ID), ClientTolerance.PROTOCOL_ID);
                }
                return;
            }
            core.events.tolerated(unit, peer(), "protocol id is not 0", ClientTolerance.PROTOCOL_ID);
        }
        Sent sent = waiting.get(frame.header().transactionId());
        if (sent == null || sent.connection() != connection
                || !waiting.remove(frame.header().transactionId(), sent)) {
            core.events.emit(DiagnosticEvent.Type.UNEXPECTED_REPLY, peer(), "no request with this transaction id");
            return;
        }
        silent.set(0);
        Pending<?> pending = sent.attempt().pending();
        UnitId unit = frame.header().unitId();
        if (!pending.unit.equals(UnitId.TCP_DIRECT) && !pending.unit.equals(unit)) {
            String detail = "the reply is from unit " + unit.value() + ", not " + pending.unit.value();
            if (!pending.limits.tolerances().contains(ClientTolerance.UNIT_ID_MISMATCH)) {
                String shown = core.events.anomaly(DiagnosticEvent.Type.UNEXPECTED_REPLY, pending.unit, peer(), detail,
                        ClientTolerance.UNIT_ID_MISMATCH, () -> core.evidence(AnomalyReports.Stage.EXCHANGE, pending,
                                null, List.of(), AnomalyReports.received(frame)));
                core.fail(pending, new ModbusProtocolException(
                        shown + " " + Events.hint(ClientTolerance.UNIT_ID_MISMATCH), Delivery.ANSWERED,
                        ClientTolerance.UNIT_ID_MISMATCH.name()));
                return;
            }
            core.events.tolerated(pending.unit, peer(), detail, ClientTolerance.UNIT_ID_MISMATCH);
        }
        core.answered(pending, frame.pdu().toByteArray());
    }

    /**
     * Drops a connection whose write can be blocked. The close of a TLS socket waits for that write, so the TCP
     * socket closes first: this ends the write.
     */
    private void abort(Connection connection, String reason) {
        closeQuietly(connection.plain());
        drop(connection, reason);
    }

    private void drop(Connection connection, String reason) {
        if (!current.compareAndSet(connection, null)) {
            return;
        }
        closeQuietly(connection.socket());
        core.events.emit(DiagnosticEvent.Type.DISCONNECTED, peer(), reason);
        for (Map.Entry<Integer, Sent> entry : waiting.entrySet()) {
            if (entry.getValue().connection() == connection && waiting.remove(entry.getKey(), entry.getValue())) {
                core.lost(entry.getValue().attempt(), "connection lost: " + reason, null);
            }
        }
    }

    private String peer() {
        return host + ":" + port;
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException e) {
            System.getLogger(TcpLink.class.getName()).log(System.Logger.Level.DEBUG, "close failed", e);
        }
    }
}
