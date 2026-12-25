# Read and write your first registers

In this tutorial you start a simulated device on your computer. Then you write a small program that connects to it,
writes a temperature, reads it back and sees a refused request. You need no real device.

You need JDK 21 or later and Maven 3.9 or later.

## 1. Start the simulator

The simulator is part of modbus-server. Get the jars of `modbus-server` and `modbus-common` from the
[Maven repository of Monindo](https://maven.monindo.com/com/monindo/protocol/modbus-server/maven-metadata.xml), or
build them from the source. In the first terminal, run:

```bash
java -cp modbus-server.jar:modbus-common.jar \
    com.monindo.protocol.modbus.server.simulator.Simulator 127.0.0.1 1502 --writable
```

The simulator has 10000 registers. Each one holds 0. Without `--writable`, it refuses every write.

## 2. Make a project

Make a Maven project and [add the dependency](../../README.md#add-the-dependency) `modbus-client`.

## 3. Write the program

Save this text as `FirstClient.java`, in the Java source directory of the project:

```java
import com.monindo.protocol.modbus.RegisterValues;
import com.monindo.protocol.modbus.UnitId;
import com.monindo.protocol.modbus.WordOrder;
import com.monindo.protocol.modbus.client.ModbusClient;

public final class FirstClient {

    public static void main(String[] args) {
        try (ModbusClient client = ModbusClient.tcp("127.0.0.1", 1502).anomalyReports(true).build()) {
            client.connect().toCompletableFuture().join();
            UnitId unit = new UnitId(1);

            RegisterValues temperature = RegisterValues.builder().putFloat(21.5f, WordOrder.ABCD).build();
            client.writeMultipleRegisters(unit, 100, temperature).toCompletableFuture().join();

            RegisterValues read = client.readHoldingRegisters(unit, 100, 2).toCompletableFuture().join();
            System.out.println("temperature: " + read.getFloat(0, WordOrder.ABCD));

            client.readHoldingRegisters(unit, 20000, 1)
                    .whenComplete((values, failure) -> System.out.println("refused: " + failure.getMessage()))
                    .exceptionally(failure -> null)
                    .toCompletableFuture().join();
        }
    }
}
```

## 4. Run it

Run the program in the second terminal. The first line is `temperature: 21.5`. The second line starts with `refused:`. The
library also writes log lines when the connection opens and closes.

## 5. Understand what happened

- `anomalyReports(true)` asks the client to log a line when a device does not follow the protocol. See
  [Report a protocol anomaly](../how-to/report-a-protocol-anomaly.md).
- `build()` opens no socket. `connect()` opens the connection.
- The unit id selects a device behind a gateway. Many devices with one address accept 1.
- A register has 16 bits. A `float` uses two registers. The word order says which register comes first: read the
  manual of the device.
- Each operation returns a `CompletionStage`. `join()` waits for its end.
- The simulator has no register 20000. It answered with an exception response, and the client gave you a failure.

## 6. Stop the simulator

Press Ctrl+C in the first terminal.

## Next steps

- [Read and write data](../how-to/read-and-write.md) of a real device.
- [How the client treats requests and failures](../explanation/requests-and-failures.md).
