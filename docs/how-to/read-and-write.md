# Read and write data

This guide shows how to exchange data with a Modbus TCP server.

1. Create the client. Give the server name. The default port is 502.

   ```java
   ModbusClient client = ModbusClient.tcp("192.0.2.10").requestTimeout(Duration.ofSeconds(2))
           .anomalyReports(true)
           .build();
   ```

2. Connect. The client opens no socket before this call.

   ```java
   client.connect().toCompletableFuture().join();
   ```

3. Read. Addresses start at 0: the register that a manual calls 40001 is often address 0.

   ```java
   UnitId unit = new UnitId(1);
   RegisterValues values = client.readHoldingRegisters(unit, 0, 4).toCompletableFuture().join();
   ```

4. Get typed values from the registers. Read the manual of the device for the word order and the decimals.

   ```java
   float temperature = values.getFloat(0, WordOrder.CDAB);
   BigDecimal energy = values.getDecimal(2, IntegerType.UINT32, WordOrder.CDAB, 2);
   ```

   The [data types reference](https://github.com/monindo/modbus-java-common/blob/main/docs/reference/data-types.md)
   gives all the types and word orders.

5. Write one register.

   ```java
   client.writeSingleRegister(unit, 10, 500).toCompletableFuture().join();
   ```

6. Write typed values. Put them in registers with a builder, then write the registers.

   ```java
   RegisterValues setpoint = RegisterValues.builder().putFloat(21.5f, WordOrder.CDAB).build();
   client.writeMultipleRegisters(unit, 100, setpoint).toCompletableFuture().join();
   ```

7. Handle failures. `delivery()` tells if the device can have received the write. When it is not `NOT_SENT` and the
   device did not refuse the write, read the value to know.

   ```java
   client.writeSingleRegister(unit, 10, 500).whenComplete((ok, failure) -> {
       if (failure instanceof ModbusExceptionResponse refused) {
           log(refused.exceptionCode());
       } else if (failure instanceof ModbusException lost && lost.delivery() != Delivery.NOT_SENT) {
           readBack(unit, 10);
       }
   });
   ```

8. Close the client when you stop.

   ```java
   client.close();
   ```

To write and read back in one call, see [Verify a write](verify-a-write.md).

For the limits and the defaults, read the [client reference](../reference/client-api.md).
