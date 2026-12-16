package com.monindo.protocol.modbus.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.codec.ModbusRequest;
import com.monindo.protocol.modbus.kb.Requirement;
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
}
