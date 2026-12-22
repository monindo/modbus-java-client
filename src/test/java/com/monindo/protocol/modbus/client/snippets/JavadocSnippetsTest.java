package com.monindo.protocol.modbus.client.snippets;

import com.monindo.protocol.modbus.DeviceIdentification;
import com.monindo.protocol.modbus.ExceptionCode;
import com.monindo.protocol.modbus.ModbusExceptionResponse;
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.WordOrder;
import com.monindo.protocol.modbus.client.ClientTolerance;
import com.monindo.protocol.modbus.client.ModbusClient;
import com.monindo.protocol.modbus.client.poll.Poller;
import com.monindo.protocol.modbus.points.Point;
import com.monindo.protocol.modbus.points.ValueType;
import java.math.BigDecimal;
import com.monindo.protocol.modbus.serial.Parity;
import com.monindo.protocol.modbus.serial.SerialMode;
import com.monindo.protocol.modbus.serial.SerialSettings;
import com.monindo.protocol.modbus.serial.SocketSerialChannel;
import com.monindo.protocol.modbus.tls.ModbusTls;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/**
 * The code examples of the Javadoc. The Javadoc shows the regions between {@code @start} and {@code @end}. They need
 * a device at a documentation address, so they only have to compile: the other tests of this module run the same
 * calls against a scripted server.
 */
class JavadocSnippetsTest {

    static void quickStart() {
        // @start region=quick-start
        try (ModbusClient client = ModbusClient.tcp("192.0.2.10").build()) {
            client.connect().toCompletableFuture().join();
            UnitId unit = new UnitId(1);

            // Holding registers 0 to 3: a float, then an unsigned 32-bit counter, low word first.
            RegisterValues registers = client.readHoldingRegisters(unit, 0, 4).toCompletableFuture().join();
            float temperature = registers.getFloat(0, WordOrder.CDAB);
            long starts = registers.getUint32(2, WordOrder.CDAB);

            client.writeSingleRegister(unit, 10, 500).toCompletableFuture().join();
        }
        // @end
    }

    @SuppressWarnings("try") // the poller only has to stay open
    static void poller(ModbusClient client) {
        // @start region=poller
        Point temperature = Point.inputRegister("temperature", 0)
                .type(ValueType.INT16).scale(new BigDecimal("0.1")).build();
        try (Poller poller = Poller.of(client, new UnitId(1))   // a connected client
                .every(Duration.ofSeconds(1), List.of(temperature))
                .onChange(sample -> System.out.println(sample.point().name() + " " + sample.value()
                        + " " + sample.failure()))
                .start()) {
            // The poller reads until you close it. poller.latest("temperature") gives the last result.
        }
        // @end
    }

    static ModbusClient builder() {
        // @start region=builder
        ModbusClient client = ModbusClient.tcp("192.0.2.10", 502)
                .requestTimeout(Duration.ofSeconds(2))   // the whole request, time in the queue included
                .readRetries(1)                          // reads only: a write is never sent again
                .listener(event -> System.out.println(event))
                .build();                                // opens nothing yet
        // @end
        return client;
    }

    static void asynchronous(ModbusClient client, UnitId unit, Consumer<Float> show, Consumer<Throwable> report) {
        // @start region=asynchronous
        client.readInputRegisters(unit, 0, 2)
                .thenApply(registers -> registers.getFloat(0, WordOrder.ABCD))
                .whenComplete((value, failure) -> {
                    if (failure == null) {
                        show.accept(value);
                    } else {
                        report.accept(failure);   // a dependent stage gets a CompletionException: see getCause()
                    }
                });
        // @end
    }

    static void writeFailure(ModbusClient client, UnitId unit, Consumer<ExceptionCode> refused,
            Runnable readBack) {
        // @start region=write-failure
        client.writeSingleRegister(unit, 10, 500).whenComplete((ok, failure) -> {
            if (failure instanceof ModbusExceptionResponse response) {
                refused.accept(response.exceptionCode());   // the device answered with an exception code
            } else if (failure != null) {
                readBack.run();   // a time-out or a lost connection: the write can have been done or not
            }
        });
        // @end
    }

    static ModbusClient tls(ModbusTls settings) {
        // @start region=tls
        ModbusClient client = ModbusClient.tcp("plc.example.com")   // port 802 once tls() is set
                .tls(settings)
                .build();
        // @end
        return client;
    }

    static ModbusClient serialGateway() {
        // @start region=serial-gateway
        InetSocketAddress gateway = new InetSocketAddress("192.0.2.20", 4001);
        ModbusClient client = ModbusClient.serial(
                        () -> SocketSerialChannel.connectTo(gateway, Duration.ofSeconds(3)),
                        SerialMode.RTU, SerialSettings.of(19200, Parity.EVEN))
                .requestTimeout(Duration.ofSeconds(1))   // above the slowest reply of the devices
                .build();
        // @end
        return client;
    }

    static List<DeviceIdentification.DeviceObject> identification(ModbusClient client, UnitId unit) {
        // @start region=device-identification
        List<DeviceIdentification.DeviceObject> objects = new ArrayList<>();
        int next = 0;
        DeviceIdentification part;
        do {
            // Access code 1: the basic objects, vendor name, product code and revision.
            part = client.readDeviceIdentification(unit, 1, next).toCompletableFuture().join();
            objects.addAll(part.objects());
            next = part.nextObjectId();
        } while (part.moreFollows());
        // @end
        return objects;
    }

    static ModbusClient tolerate() {
        // @start region=tolerate
        // The log said: "refused by strict mode. To accept it, add .tolerate(ClientTolerance.TRAILING_BYTES)".
        ModbusClient client = ModbusClient.tcp("192.0.2.10")
                .tolerate(ClientTolerance.TRAILING_BYTES)
                .build();
        // @end
        return client;
    }

    static CompletionStage<Void> broadcast(ModbusClient serialClient) {
        // @start region=broadcast
        // Every slave of the line writes; none answers. The stage completes after the turnaround delay.
        CompletionStage<Void> sent = serialClient.writeSingleRegister(UnitId.BROADCAST, 0, 1);
        // @end
        return sent;
    }
}
