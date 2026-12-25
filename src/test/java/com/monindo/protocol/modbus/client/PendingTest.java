package com.monindo.protocol.modbus.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.monindo.protocol.modbus.ModbusConnectionException;
import com.monindo.protocol.modbus.ModbusTimeoutException;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.ModbusRequest;
import com.monindo.protocol.modbus.kb.Requirement;
import com.monindo.protocol.modbus.transport.Events;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class PendingTest {

    private static final Limits LIMITS = new Limits(Duration.ofMinutes(1), null, 1, Set.of(), false,
            RegisterWrites.BOTH);

    private static Pending<Object> read(Limits limits) {
        return new Pending<>(new UnitId(1), new ModbusRequest.ReadHoldingRegisters(0, 1), response -> response, limits,
                null, null);
    }

    @Test
    @Tag("security")
    @Requirement("SEC-AVAIL-001")
    void whatAnAttemptHoldsIsAlwaysFreedOnce() {
        Pending<Object> pending = read(LIMITS);
        AtomicInteger first = new AtomicInteger();
        AtomicInteger second = new AtomicInteger();
        AtomicInteger late = new AtomicInteger();
        pending.onRelease(first::incrementAndGet);
        pending.onRelease(second::incrementAndGet);
        assertThat(first).hasValue(1);
        pending.release();
        pending.release();
        assertThat(second).hasValue(1);
        pending.done.set(true);
        pending.onRelease(late::incrementAndGet);
        assertThat(late).hasValue(1);
    }

    @Test
    @Tag("security")
    @Requirement("SEC-AVAIL-001")
    void twoFailuresOfOneAttemptSendTheReadAgainOnce() {
        AtomicInteger submitted = new AtomicInteger();
        Link link = new Link() {
            @Override
            public void connect() {
            }

            @Override
            public void submit(Pending<?> pending) {
                submitted.incrementAndGet();
            }

            @Override
            public void submitFirst(Pending<?> pending) {
                submit(pending);
            }

            @Override
            public void timedOut(Pending<?> pending) {
            }

            @Override
            public void abandon(Pending<?> pending) {
            }

            @Override
            public boolean isConnected() {
                return true;
            }

            @Override
            public void close() {
            }
        };
        try (ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor()) {
            Core core = new Core(new Events(null), 4, LIMITS, timer, Runnable::run, "tcp", "192.0.2.1");
            List<Pending<?>> seen = new ArrayList<>();
            core.link(new Recording(link, seen));
            var result = core.submit(read(LIMITS));
            Pending.Attempt first = seen.get(0).current();
            core.fail(first, new ModbusConnectionException("lost"));
            core.fail(first, new ModbusTimeoutException("late"));
            assertThat(submitted).hasValue(2);
            assertThat(result).isNotDone();
            core.fail(seen.get(0).current(), new ModbusConnectionException("lost again"));
            assertThat(result).isCompletedExceptionally();
            timer.shutdownNow();
        }
    }

    /** A cancel or a close can come between the two attempts of a read: nothing stays behind and the read ends. */
    @Test
    @Tag("security")
    @Requirement("SEC-AVAIL-001")
    void aCancelOrACloseBetweenTwoAttemptsEndsTheRead() {
        for (boolean close : new boolean[] {false, true}) {
            try (ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1)) {
                timer.setRemoveOnCancelPolicy(true);
                Core core = new Core(new Events(null), 1, LIMITS, timer, Runnable::run, "tcp", "192.0.2.1");
                List<Pending<?>> seen = new ArrayList<>();
                core.link(new Recording(null, seen));
                var result = core.submit(read(LIMITS));
                // The first attempt frees what it holds just before the second one starts.
                seen.get(0).onRelease(close ? core::close : () -> result.cancel(false));
                core.fail(seen.get(0).current(), new ModbusConnectionException("lost"));
                assertThat(result).isCompletedExceptionally();
                assertThat(timer.getQueue()).isEmpty();
                timer.shutdownNow();
            }
        }
    }

    private record Recording(Link to, List<Pending<?>> seen) implements Link {
        @Override
        public void connect() {
        }

        @Override
        public void submit(Pending<?> pending) {
            seen.add(pending);
            if (to != null) {
                to.submit(pending);
            }
        }

        @Override
        public void submitFirst(Pending<?> pending) {
            submit(pending);
        }

        @Override
        public void timedOut(Pending<?> pending) {
        }

        @Override
        public void abandon(Pending<?> pending) {
        }

        @Override
        public boolean isConnected() {
            return true;
        }

        @Override
        public void close() {
        }
    }
}
