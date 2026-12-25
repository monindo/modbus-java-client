package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.RtuFramer;
import com.monindo.protocol.modbus.serial.SerialChannel;
import com.monindo.protocol.modbus.serial.SerialSettings;
import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.DelayQueue;
import java.util.concurrent.Delayed;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** An RTU line in memory with slaves on it. It notes the calls that a virtual thread makes. */
public final class FakeBus {

    /** One slave: its memory, how long it takes to answer, and what it does to its frame. */
    public static final class Slave extends FakeSlave {
        public volatile long delayMillis;
        public volatile java.util.function.UnaryOperator<byte[]> damage = frame -> frame;
    }

    /** A request as it was on the line. */
    public record Request(int unit, int function, long nanos) {
    }

    private record Bytes(byte[] data, long due) implements Delayed {
        @Override
        public long getDelay(TimeUnit unit) {
            return unit.convert(due - System.nanoTime(), TimeUnit.NANOSECONDS);
        }

        @Override
        public int compareTo(Delayed other) {
            return Long.compare(due, ((Bytes) other).due);
        }
    }

    private static final byte[] END = new byte[0];

    final Map<Integer, Slave> slaves = new ConcurrentHashMap<>();
    public final List<Request> requests = new CopyOnWriteArrayList<>();
    final Set<String> virtualCalls = new ConcurrentSkipListSet<>();
    final Set<String> calls = new ConcurrentSkipListSet<>();
    public final AtomicInteger opens = new AtomicInteger();
    public final AtomicInteger open = new AtomicInteger();
    final AtomicInteger mostOpen = new AtomicInteger();
    public volatile boolean echo;
    volatile boolean failOpen;
    volatile boolean failWrite;
    volatile long closeMillis;

    /** The slave with this address, made at the first call. */
    public Slave slave(int unit) {
        return slaves.computeIfAbsent(unit, u -> new Slave());
    }

    private void note(String call) {
        calls.add(call);
        if (Thread.currentThread().isVirtual()) {
            virtualCalls.add(call);
        }
    }

    /** A new channel on the line. */
    public SerialChannel channel() {
        return new Channel();
    }

    private final class Channel implements SerialChannel {

        private final DelayQueue<Bytes> in = new DelayQueue<>();
        private volatile boolean isOpen;

        @Override
        public void open(SerialSettings settings) throws IOException {
            note("open");
            if (failOpen) {
                throw new IOException("scripted open failure");
            }
            opens.incrementAndGet();
            mostOpen.accumulateAndGet(open.incrementAndGet(), Math::max);
            isOpen = true;
        }

        @Override
        public int read(byte[] buffer, int offset, int length, Duration timeout) throws IOException {
            note("read");
            try {
                Bytes next = in.poll(timeout.toNanos(), TimeUnit.NANOSECONDS);
                if (next == null) {
                    return 0;
                }
                if (next.data() == END) {
                    in.add(next);
                    throw new IOException("closed");
                }
                int count = Math.min(length, next.data().length);
                System.arraycopy(next.data(), 0, buffer, offset, count);
                if (count < next.data().length) {
                    in.add(new Bytes(Arrays.copyOfRange(next.data(), count, next.data().length), next.due()));
                }
                return count;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
        }

        @Override
        public void write(byte[] data) throws IOException {
            note("write");
            if (failWrite || !isOpen) {
                throw new IOException("scripted write failure");
            }
            long now = System.nanoTime();
            if (echo) {
                in.add(new Bytes(data.clone(), now));
            }
            int unit = data[0] & 0xFF;
            byte[] pdu = Arrays.copyOfRange(data, 1, data.length - 2);
            requests.add(new Request(unit, pdu[0], now));
            Slave slave = slaves.get(unit);
            byte[] answer = slave == null ? null : slave.answer(unit, pdu);
            if (answer != null) {
                in.add(new Bytes(slave.damage.apply(RtuFramer.encode(new UnitId(unit), answer)),
                        now + Duration.ofMillis(slave.delayMillis).toNanos()));
            }
        }

        @Override
        public void drain() {
            note("drain");
        }

        @Override
        public void transmit(boolean transmit) {
            note("transmit");
        }

        @Override
        public void discardInput() {
            note("discardInput");
            // An item of the future is not there yet.
            for (Bytes b = in.poll(); b != null; b = in.poll()) {
                if (b.data() == END) {
                    in.add(b);
                    return;
                }
            }
        }

        @Override
        public void close() {
            note("close");
            if (isOpen) {
                isOpen = false;
                try {
                    Thread.sleep(closeMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                open.decrementAndGet();
                in.add(new Bytes(END, Long.MIN_VALUE / 2 + System.nanoTime()));
            }
        }
    }
}
