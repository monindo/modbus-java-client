package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.UnitId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Reads of 100 registers from a running server, such as the simulator of modbus-server. It is not a test: run its main
 * method with a host and a port.
 */
public final class ClientBenchmark {

    private static final int REQUESTS = 50_000;

    private ClientBenchmark() {
    }

    public static void main(String[] args) {
        for (int inFlight : new int[] {1, 16}) {
            try (ModbusClient client = ModbusClient.tcp(args[0], Integer.parseInt(args[1])).maxInFlight(inFlight)
                    .maxPendingRequests(inFlight).build()) {
                client.connect().toCompletableFuture().join();
                for (int round = 0; round < 3; round++) {
                    List<CompletableFuture<?>> window = new ArrayList<>(inFlight);
                    long begin = System.nanoTime();
                    for (int i = 0; i < REQUESTS; i += inFlight) {
                        for (int j = 0; j < inFlight; j++) {
                            window.add(client.readHoldingRegisters(new UnitId(1), 0, 100).toCompletableFuture());
                        }
                        CompletableFuture.allOf(window.toArray(CompletableFuture[]::new)).join();
                        window.clear();
                        // A slot is free just after its stage completes.
                        Thread.onSpinWait();
                    }
                    System.out.println(inFlight + " in flight: "
                            + REQUESTS * 1_000_000_000L / (System.nanoTime() - begin) + " requests/s");
                }
            }
        }
    }
}
