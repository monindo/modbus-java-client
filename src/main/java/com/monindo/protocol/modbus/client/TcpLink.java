package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.DecodeException;
import com.monindo.protocol.modbus.DiagnosticEvent;
import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.ModbusProtocolException;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.Mbap;
import com.monindo.protocol.modbus.tls.ModbusTls;
import com.monindo.protocol.modbus.transport.AnomalyReports;
import com.monindo.protocol.modbus.transport.Events;
import com.monindo.protocol.modbus.transport.MbapStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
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

    /** After this many requests in a row without answer, the connection is opened again. */
    private static final int SILENT_LIMIT = 3;

    private final Core core;
    private final String host;
    private final int port;
    private final ModbusTls tls;
    private final Duration connectTimeout;
    private final Duration receiveTimeout;
    private final Duration reconnectDelay;
    private final boolean autoReconnect;
    private final ScheduledExecutorService scheduler;
    private final Semaphore window;
    private final BlockingQueue<Pending.Attempt> queue = new LinkedBlockingQueue<>();
    private final Map<Integer, Sent> waiting = new ConcurrentHashMap<>();
    private final ReentrantLock lock = new ReentrantLock();
    private final AtomicReference<Connection> current = new AtomicReference<>();
    /** Requests in a row without answer. */
    private final AtomicInteger silent = new AtomicInteger();
    private volatile Pending<?> writing;
    private volatile Socket connecting;
    private volatile boolean closed;
    private Thread writer;
    private long lastFailure;
    private boolean failedBefore;
    private boolean connectedBefore;
    private int transaction;

    private record Connection(Socket socket, OutputStream out) {
    }

    private record Sent(Pending.Attempt attempt, Connection connection) {
    }

    TcpLink(Core core, String host, int port, ModbusTls tls, Duration connectTimeout, Duration receiveTimeout,
            Duration reconnectDelay, boolean autoReconnect, int maxInFlight, ScheduledExecutorService scheduler) {
        this.core = core;
        this.host = host;
        this.port = port;
        this.tls = tls;
        this.connectTimeout = connectTimeout;
        this.receiveTimeout = receiveTimeout;
        this.reconnectDelay = reconnectDelay;
        this.autoReconnect = autoReconnect;
        this.scheduler = scheduler;
        this.window = new Semaphore(maxInFlight);
    }

    @Override
    public void connect() throws IOException {
        lock.lock();
        try {
            if (current.get() == null) {
                open();
            }
            if (writer == null) {
                writer = Thread.ofVirtual().name("modbus-client-writer").start(this::write);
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
        return current.get() != null;
    }

    @Override
    public void abandon(Pending<?> pending) {
        queue.removeIf(a -> a.pending() == pending);
        waiting.values().removeIf(s -> s.attempt().pending() == pending);
    }

    /** It runs on the timer thread, so it takes no lock that a connection attempt holds. */
    @Override
    public void timedOut(Pending<?> pending) {
        queue.removeIf(a -> a.pending() == pending);
        Connection connection = current.get();
        boolean stuck = writing == pending;
        if (waiting.values().removeIf(s -> s.attempt().pending() == pending)) {
            stuck |= silent.incrementAndGet() >= SILENT_LIMIT;
        }
        if (stuck && connection != null) {
            drop(connection, "no answer");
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
            drop(connection, "closed");
        }
        Thread thread = writer;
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

    /** Opens a connection. The caller holds the lock. */
    private void open() throws IOException {
        if (closed) {
            throw new IOException("closed");
        }
        Socket socket = new Socket();
        connecting = socket;
        ScheduledFuture<?> watchdog = scheduler.schedule(() -> closeQuietly(socket), connectTimeout.toMillis(),
                TimeUnit.MILLISECONDS);
        try {
            socket.setTcpNoDelay(true);
            socket.setKeepAlive(true);
            socket.connect(new InetSocketAddress(host, port), Math.toIntExact(connectTimeout.toMillis()));
            Socket used = tls == null ? socket : secure(socket);
            Connection connection = new Connection(used, used.getOutputStream());
            current.set(connection);
            silent.set(0);
            Thread.ofVirtual().name("modbus-client-reader").start(() -> read(connection));
            core.events.emit(connectedBefore ? DiagnosticEvent.Type.RECONNECTED : DiagnosticEvent.Type.CONNECTED,
                    peer(), "connection open");
            connectedBefore = true;
            failedBefore = false;
        } catch (IOException e) {
            closeQuietly(socket);
            failedBefore = true;
            lastFailure = System.nanoTime();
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
                    send(attempt);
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
                if (!autoReconnect || failedBefore && System.nanoTime() - lastFailure < reconnectDelay.toNanos()) {
                    throw new IOException("not connected");
                }
                open();
                connection = current.get();
                if (connection == null) {
                    throw new IOException("connection lost while it opened");
                }
            }
            do {
                transaction = transaction + 1 & 0xFFFF;
            } while (waiting.containsKey(transaction));
            id = transaction;
            sent = new Sent(attempt, connection);
            waiting.put(id, sent);
        } catch (IOException e) {
            ModbusConnectionException failure = new ModbusConnectionException("cannot connect to " + peer());
            failure.initCause(e);
            core.fail(attempt, failure);
            return;
        } finally {
            lock.unlock();
        }
        try {
            writing = pending;
            connection.out().write(Mbap.encode(id, pending.unit, pending.pdu));
            connection.out().flush();
        } catch (IOException e) {
            drop(connection, "write failed");
            // The connection can have been dropped before this request was registered.
            if (waiting.remove(id, sent)) {
                core.fail(attempt, new ModbusConnectionException("connection lost: write failed"));
            }
        } finally {
            writing = null;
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
            core.events.anomaly(DiagnosticEvent.Type.MALFORMED_FRAME, peer(), e.getMessage(), null,
                    () -> core.evidence(AnomalyReports.Stage.MBAP, null, e.reason(), List.of(),
                            new AnomalyReports.Frame(true, true, stream.header())));
            return "the stream is out of step";
        }
    }

    private void received(Connection connection, Mbap.Frame frame) {
        if (frame.header().protocolId() != Mbap.PROTOCOL_ID) {
            if (!core.tolerances.contains(ClientTolerance.PROTOCOL_ID)) {
                Sent refused = waiting.get(frame.header().transactionId());
                Pending<?> asked = refused != null && refused.connection() == connection
                        ? refused.attempt().pending() : null;
                String detail = core.events.anomaly(DiagnosticEvent.Type.UNEXPECTED_REPLY, peer(),
                        "protocol id is not 0", ClientTolerance.PROTOCOL_ID, () -> core.evidence(
                                AnomalyReports.Stage.MBAP, asked, null, List.of(), AnomalyReports.received(frame)));
                if (asked != null) {
                    asked.discarded = detail + " " + Events.hint(ClientTolerance.PROTOCOL_ID);
                }
                return;
            }
            core.events.tolerated(peer(), "protocol id is not 0", ClientTolerance.PROTOCOL_ID);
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
            if (!core.tolerances.contains(ClientTolerance.UNIT_ID_MISMATCH)) {
                String shown = core.events.anomaly(DiagnosticEvent.Type.UNEXPECTED_REPLY, peer(), detail,
                        ClientTolerance.UNIT_ID_MISMATCH, () -> core.evidence(AnomalyReports.Stage.EXCHANGE, pending,
                                null, List.of(), AnomalyReports.received(frame)));
                core.fail(pending, new ModbusProtocolException(
                        shown + " " + Events.hint(ClientTolerance.UNIT_ID_MISMATCH)));
                return;
            }
            core.events.tolerated(peer(), detail, ClientTolerance.UNIT_ID_MISMATCH);
        }
        core.answered(pending, frame.pdu().toByteArray());
    }

    private void drop(Connection connection, String reason) {
        if (!current.compareAndSet(connection, null)) {
            return;
        }
        closeQuietly(connection.socket());
        core.events.emit(DiagnosticEvent.Type.DISCONNECTED, peer(), reason);
        for (Map.Entry<Integer, Sent> entry : waiting.entrySet()) {
            if (entry.getValue().connection() == connection && waiting.remove(entry.getKey(), entry.getValue())) {
                core.fail(entry.getValue().attempt(), new ModbusConnectionException("connection lost: " + reason));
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
