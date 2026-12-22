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
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class PendingTest {

    @Test
    @Tag("security")
    @Requirement("SEC-AVAIL-001")
    void whatAnAttemptHoldsIsAlwaysFreedOnce() {
        Pending<Object> pending = new Pending<>(new UnitId(1), new ModbusRequest.ReadHoldingRegisters(0, 1),
                response -> response);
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
            Core core = new Core(new Events(null), 4, Duration.ofMinutes(1), 1, timer, Runnable::run, Set.of(), "tcp",
                    "192.0.2.1");
            List<Pending<?>> seen = new ArrayList<>();
            core.link(new Recording(link, seen));
            var result = core.submit(new UnitId(1), new ModbusRequest.ReadHoldingRegisters(0, 1), r -> r);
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

    private record Recording(Link to, List<Pending<?>> seen) implements Link {
        @Override
        public void connect() {
        }

        @Override
        public void submit(Pending<?> pending) {
            seen.add(pending);
            to.submit(pending);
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
