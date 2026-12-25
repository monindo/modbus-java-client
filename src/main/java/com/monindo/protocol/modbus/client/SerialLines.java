package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.Delivery;
import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.serial.SerialChannel;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The serial ports that several parts of an application share. Only one master can use a serial line, but each device of
 * the line can have its own part in the application. Each part {@linkplain #join joins} the line of its port and gets a
 * {@link Lease}. All leases of a port use one {@link ModbusClient}, so their requests go one at a time.
 *
 * {@snippet class=JavadocSnippetsTest region=serial-lines}
 *
 * <h2 id="settings">Where a setting goes</h2>
 * <ul>
 *   <li>What is the same for all ports goes in the {@code setup} of {@link #of(Function, Consumer)}: the request time
 *       limit, the listener, the number of waiting requests.</li>
 *   <li>What depends on the port goes in its {@link LineOptions}: an echo, a longer silence before a request. They
 *       replace the values of the {@code setup}.</li>
 *   <li>What depends on the device goes in its {@link UnitOptions}: the response time limit, the read retries, the
 *       faults to accept, the functions that write registers.</li>
 * </ul>
 *
 * <p>All users of a port need the same mode, {@link SerialSettings} and line options. A join with another value is refused
 * while the port is in use.
 *
 * <h2 id="lifecycle">Lifecycle of a port</h2>
 * <ul>
 *   <li>The first {@link Lease#connect()} opens the port.</li>
 *   <li>The close of a lease fails the requests of this lease only, also the one on the line. The others continue.</li>
 *   <li>The close of the last lease closes the port. The next user can then join with other settings and
 *       options. Its open waits up to 10 seconds for the end of the close.</li>
 * </ul>
 *
 * <h2 id="names">Names of ports</h2>
 * A port is known by its name. The library cannot know that two names are the same port, for example
 * {@code /dev/ttyUSB0} and a link to it. Always use the same name for a port. With two names, the second open fails, or
 * two masters disturb each other on the line: this depends on the operating system.
 *
 * <p>The class is thread-safe. It has at most {@value #MAX_PORTS} ports.
 */
public final class SerialLines implements AutoCloseable {

    /** The most ports of one instance, 256. */
    public static final int MAX_PORTS = 256;

    /** How long an open waits for the close of the same port. */
    private static final int CLOSE_SECONDS = 10;

    private final Function<String, ? extends SerialChannel> ports;
    private final Consumer<ModbusClient.Builder> setup;
    private final ReentrantLock lock = new ReentrantLock();
    /** Guarded by the lock. */
    private final Map<String, Line> lines = new HashMap<>();
    /** The ports whose last user left, until they are closed. Guarded by the lock. */
    private final Map<String, CompletableFuture<Void>> closing = new HashMap<>();
    private boolean closed;

    /** One port that is in use. */
    private static final class Line {
        private final String port;
        private final SerialMode mode;
        private final SerialSettings settings;
        /** What the setup gave, before the options of the first user. */
        private final LineSettings setup;
        /** What the line uses. */
        private final LineSettings used;
        private final ModbusClient client;
        private final List<Lease> leases = new ArrayList<>();

        Line(String port, SerialMode mode, SerialSettings settings, LineOptions options,
                ModbusClient.Builder builder) {
            this.port = port;
            this.mode = mode;
            this.settings = settings;
            this.setup = builder.line();
            LineSettings all = options.over(setup);
            this.used = all.inEffect(mode, settings);
            this.client = builder.line(all).build();
        }

        /** Refuses a user that needs something else than what the line uses. */
        void check(SerialMode otherMode, SerialSettings otherSettings, LineOptions options) {
            String inUse = "the port " + port + " is in use with ";
            if (mode != otherMode || !settings.equals(otherSettings)) {
                throw new IllegalStateException(inUse + describe(mode, settings) + ", not "
                        + describe(otherMode, otherSettings));
            }
            String differences = used.differences(options.over(setup).inEffect(mode, settings));
            if (!differences.isEmpty()) {
                throw new IllegalStateException(inUse + differences);
            }
        }
    }

    private SerialLines(Function<String, ? extends SerialChannel> ports, Consumer<ModbusClient.Builder> setup) {
        this.ports = Objects.requireNonNull(ports, "ports");
        this.setup = Objects.requireNonNull(setup, "setup");
    }

    /**
     * Creates the lines with the default settings of a client.
     *
     * @param ports gives a new channel for the name of a port, for example {@code JSerialCommChannel::of}; it is called
     *              each time the port opens
     * @return the lines; no port is open yet
     */
    public static SerialLines of(Function<String, ? extends SerialChannel> ports) {
        return new SerialLines(ports, builder -> { });
    }

    /**
     * Creates the lines.
     *
     * @param ports gives a new channel for the name of a port, for example {@code JSerialCommChannel::of}; it is called
     *              each time the port opens
     * @param setup sets the client of each line, for example its listener; it is called when the first user joins a
     *              port. What differs from one port to the next goes in the {@link LineOptions}, and from one device to
     *              the next in the {@link UnitOptions}
     * @return the lines; no port is open yet
     */
    public static SerialLines of(Function<String, ? extends SerialChannel> ports,
            Consumer<ModbusClient.Builder> setup) {
        return new SerialLines(ports, setup);
    }

    /**
     * Joins the line of a port, without options of its own. This opens nothing: call {@link Lease#connect()}. It is the
     * same as {@link #join(String, SerialMode, SerialSettings, LineOptions)} with {@link LineOptions#DEFAULT}.
     *
     * @param port     the name of the port, always the same one for the same port
     * @param mode     RTU or ASCII, as all the devices of the line use
     * @param settings the line settings of all the devices of the line
     * @return the lease; close it when its user stops
     * @throws IllegalStateException    if the port is in use with another mode, other settings or other options: the
     *                                  message gives both values; also if this instance is closed or has 256 ports
     * @throws IllegalArgumentException if the mode is RTU and the settings have 7 data bits
     */
    public Lease join(String port, SerialMode mode, SerialSettings settings) {
        return join(port, mode, settings, LineOptions.DEFAULT);
    }

    /**
     * Joins the line of a port with the options of this line. This opens nothing: call {@link Lease#connect()}.
     *
     * {@snippet class=JavadocSnippetsTest region=line-options}
     *
     * <p>For the first user of a port, the {@code setup} runs, then the options replace its values. For the next users,
     * the values that apply must be equal to those in use:
     * <ul>
     *   <li>An option that is not set stands for the value that the {@code setup} gave to this line.</li>
     *   <li>On an RTU line, a silence shorter than the inter-frame delay of the line settings counts as this delay,
     *       because the client uses this delay.</li>
     *   <li>An option without effect in the mode is not compared.</li>
     * </ul>
     *
     * <p>A join that is refused changes nothing for the users of the line.
     *
     * @param port     the name of the port, always the same one for the same port
     * @param mode     RTU or ASCII, as all the devices of the line use
     * @param settings the line settings of all the devices of the line
     * @param options  what this line needs apart from its line settings, for example for its adapter
     * @return the lease; close it when its user stops
     * @throws IllegalStateException    if the port is in use with another mode, other settings or other options: the
     *                                  message gives both values; also if this instance is closed or has 256 ports
     * @throws IllegalArgumentException if the mode is RTU and the settings have 7 data bits
     */
    public Lease join(String port, SerialMode mode, SerialSettings settings, LineOptions options) {
        Objects.requireNonNull(port, "port");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(options, "options");
        lock.lock();
        try {
            if (closed) {
                throw new IllegalStateException("the serial lines are closed");
            }
            Line line = lines.get(port);
            if (line == null) {
                if (lines.size() + closing.size() >= MAX_PORTS && !closing.containsKey(port)) {
                    throw new IllegalStateException("at most " + MAX_PORTS + " ports");
                }
                line = new Line(port, mode, settings, options, builder(port, mode, settings));
                lines.put(port, line);
            } else {
                line.check(mode, settings, options);
            }
            Lease lease = new Lease(line);
            line.leases.add(lease);
            return lease;
        } finally {
            lock.unlock();
        }
    }

    private ModbusClient.Builder builder(String port, SerialMode mode, SerialSettings settings) {
        CompletableFuture<Void> before = closing.get(port);
        ModbusClient.Builder builder = ModbusClient.serial(() -> {
            awaitClose(port, before);
            return ports.apply(port);
        }, mode, settings);
        setup.accept(builder);
        return builder;
    }

    /** Runs on the thread of the new line, so only this line waits. */
    private static void awaitClose(String port, CompletableFuture<Void> before) {
        if (before == null) {
            return;
        }
        try {
            before.get(CLOSE_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("closed", e);
        } catch (TimeoutException | ExecutionException e) {
            throw new IllegalStateException("the port " + port + " did not close", e);
        }
    }

    private static String describe(SerialMode mode, SerialSettings s) {
        return mode + " " + s.baudRate() + " bit/s " + s.dataBits() + s.parity().name().charAt(0) + s.stopBits();
    }

    private void leave(Lease lease) {
        Line line = lease.line;
        CompletableFuture<Void> ended = null;
        lock.lock();
        try {
            line.leases.remove(lease);
            if (line.leases.isEmpty()) {
                // From now on, the next user gets a new line.
                lines.remove(line.port);
                CompletableFuture<Void> before = closing.get(line.port);
                ended = before == null ? line.client.lineEnded()
                        : CompletableFuture.allOf(before, line.client.lineEnded());
                closing.put(line.port, ended);
            }
        } finally {
            lock.unlock();
        }
        if (ended == null) {
            line.client.close(lease.owner);
            return;
        }
        CompletableFuture<Void> last = ended;
        line.client.close();
        last.whenComplete((nothing, failure) -> {
            lock.lock();
            try {
                closing.remove(line.port, last);
            } finally {
                lock.unlock();
            }
        });
    }

    /** Closes all leases, and so all ports. A second call does nothing. */
    @Override
    public void close() {
        List<Lease> leases = new ArrayList<>();
        lock.lock();
        try {
            closed = true;
            lines.values().forEach(line -> leases.addAll(line.leases));
        } finally {
            lock.unlock();
        }
        leases.forEach(Lease::close);
    }

    /** The right of one user to use a line. The class is thread-safe. */
    public final class Lease implements AutoCloseable {

        private final Line line;
        private final Owner owner = new Owner();
        private final AtomicBoolean left = new AtomicBoolean();

        private Lease(Line line) {
            this.line = line;
        }

        /**
         * Opens the port, if no other user opened it before. Call it before the first request.
         *
         * @return a stage that completes when the line is open, or fails with a {@link ModbusConnectionException}. After
         *         a failure, the next request tries to open the port again
         */
        public CompletionStage<Void> connect() {
            if (left.get()) {
                return CompletableFuture.failedFuture(new ModbusConnectionException("this user of the line is closed",
                        Delivery.NOT_SENT));
            }
            return line.client.connect();
        }

        /**
         * Gives a view of one slave, with the settings of the line.
         *
         * @param unit the slave address 1 to 247, or {@link UnitId#BROADCAST} to write to all slaves
         * @return the view; its requests fail once this lease is closed
         */
        public ModbusUnit unit(UnitId unit) {
            return unit(unit, UnitOptions.DEFAULT);
        }

        /**
         * Gives a view of one slave with its own settings.
         *
         * @param unit    the slave address 1 to 247, or {@link UnitId#BROADCAST} to write to all slaves
         * @param options the settings of the slave; a setting that is not set comes from the line
         * @return the view; its requests fail once this lease is closed
         * @throws IllegalArgumentException if a tolerance applies to TCP only: {@link ClientTolerance#UNIT_ID_MISMATCH}
         *                                  or {@link ClientTolerance#PROTOCOL_ID}
         */
        public ModbusUnit unit(UnitId unit, UnitOptions options) {
            return line.client.unit(unit, options, owner);
        }

        /**
         * Leaves the line. The requests of this lease fail with a {@link ModbusConnectionException}. The last lease of a
         * port closes it. A second call does nothing.
         */
        @Override
        public void close() {
            if (left.compareAndSet(false, true)) {
                leave(this);
            }
        }
    }
}
