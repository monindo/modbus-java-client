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
import com.monindo.protocol.modbus.Delivery;
import com.monindo.protocol.modbus.ModbusException;
import com.monindo.protocol.modbus.ModbusTimeoutException;
import com.monindo.protocol.modbus.client.LineOptions;
import com.monindo.protocol.modbus.client.ModbusUnit;
import com.monindo.protocol.modbus.client.RegisterWrites;
import com.monindo.protocol.modbus.client.SerialLines;
import com.monindo.protocol.modbus.client.UnitOptions;
import com.monindo.protocol.modbus.client.WriteNotVerifiedException;
import com.monindo.protocol.modbus.client.poll.ReadPlan;
import com.monindo.protocol.modbus.client.poll.Sample;
import com.monindo.protocol.modbus.points.PointValue;
import com.monindo.protocol.modbus.serial.SerialChannel;
import java.io.IOException;
import java.net.InetAddress;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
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

    static ModbusClient addressResolver() {
        // @start region=address-resolver
        ModbusClient client = ModbusClient.tcp("plc.example.com")
                .addressResolver(host -> {
                    InetAddress address = InetAddress.getByName(host);
                    if (!address.isSiteLocalAddress()) {
                        throw new IOException("not an address of the plant network");   // the client does not connect
                    }
                    return address;
                })
                .build();
        // @end
        return client;
    }

    static void unitOptions(ModbusClient client) {
        // @start region=unit-options
        ModbusUnit meter = client.unit(new UnitId(7), UnitOptions.builder()
                .responseTimeout(Duration.ofMillis(300))      // from the end of the send
                .readRetries(1)
                .tolerate(ClientTolerance.EXTRA_DATA)
                .build());                                    // the rest comes from the client
        meter.readHoldingRegisters(0, 2);
        // @end
    }

    static void registerWrites(ModbusClient client) {
        // @start region=register-writes
        ModbusUnit meter = client.unit(new UnitId(7), UnitOptions.builder()
                .registerWrites(RegisterWrites.MULTIPLE_ONLY)     // the device does not have function 06
                .build());
        Point limit = Point.holdingRegister("limit", 20).build();
        ModbusClient.await(meter.write(limit, PointValue.of(50)));   // function 16, with one register
        // @end
    }

    static void unitView(ModbusClient client) {
        // @start region=unit-view
        Point setpoint = Point.holdingRegister("setpoint", 10).scale(new BigDecimal("0.1")).build();
        ModbusUnit oven = client.unit(new UnitId(3));
        RegisterValues registers = ModbusClient.await(oven.readHoldingRegisters(0, 4));
        ModbusClient.await(oven.write(setpoint, PointValue.of(new BigDecimal("180.5"))));   // register 10: 1805
        // @end
        registers.size();
    }

    static void readPlan(ModbusUnit unit, List<Point> points, BooleanSupplier running) throws InterruptedException {
        // @start region=read-plan
        ReadPlan plan = ReadPlan.of(points);              // once: it remembers what the device refused
        while (running.getAsBoolean()) {
            for (Sample sample : ModbusClient.await(unit.read(plan))) {
                System.out.println(sample.point().name() + " " + sample.value() + " " + sample.failure());
            }
            Thread.sleep(1_000);
        }
        // @end
    }

    static void writeVerified(ModbusUnit unit, Point setpoint, Consumer<String> report) {
        // @start region=write-verified
        try {
            PointValue held = ModbusClient.await(unit.writeVerified(setpoint, PointValue.of(21)));
            report.accept("done: " + held);
        } catch (WriteNotVerifiedException e) {
            report.accept("the device confirmed the write, but it holds " + e.readBack());   // empty: not known
        } catch (ModbusException e) {
            report.accept(e.delivery() == Delivery.NOT_SENT ? "not sent" : "not known: " + e.getMessage());
        }
        // @end
    }

    static void serialLines(Function<String, SerialChannel> ports) {
        // @start region=serial-lines
        SerialSettings settings = SerialSettings.of(9600, Parity.EVEN);
        try (SerialLines lines = SerialLines.of(ports);   // for example JSerialCommChannel::of
                SerialLines.Lease pump = lines.join("/dev/ttyUSB0", SerialMode.RTU, settings);
                SerialLines.Lease meter = lines.join("/dev/ttyUSB0", SerialMode.RTU, settings)) {
            ModbusClient.await(pump.connect());           // opens the port
            ModbusClient.await(meter.connect());          // it is open already
            ModbusClient.await(pump.unit(new UnitId(1)).writeSingleRegister(0, 1));
            ModbusClient.await(meter.unit(new UnitId(2)).readInputRegisters(0, 2));
        }                                                 // the last lease closes the port
        // @end
    }

    static void lineOptions(SerialLines lines, SerialSettings settings) {
        // @start region=line-options
        LineOptions adapter = LineOptions.builder()
                .silenceBeforeRequest(Duration.ofMillis(20))  // a slow transceiver
                .localEcho(true)                              // the adapter gives back what the client sends
                .build();                                     // the rest comes from the setup of the lines
        SerialLines.Lease pump = lines.join("/dev/ttyUSB0", SerialMode.RTU, settings, adapter);
        SerialLines.Lease meter = lines.join("/dev/ttyUSB1", SerialMode.RTU, settings);
        // @end
    }

    static void await(ModbusClient client, UnitId unit) {
        // @start region=await
        try {
            RegisterValues registers = ModbusClient.await(client.readHoldingRegisters(unit, 0, 4));
            System.out.println(registers);
        } catch (ModbusTimeoutException e) {              // the exception itself, no CompletionException
            System.out.println("no answer; the line brought " + e.received());
        }
        // @end
    }
}
