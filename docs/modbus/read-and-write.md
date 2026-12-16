# Read and write data

This guide shows how to exchange data with a Modbus TCP server.

1. Create the client. Give the server name. The default port is 502.

   ```java
   ModbusClient client = ModbusClient.tcp("192.0.2.10").requestTimeout(Duration.ofSeconds(2)).build();
   ```

2. Connect. The client opens no socket before this call.

   ```java
   client.connect().toCompletableFuture().join();
   ```

3. Read. Addresses start at 0: the register that a manual calls 40001 is often address 0.

   ```java
   UnitId unit = new UnitId(1);
   RegisterValues values = client.readHoldingRegisters(unit, 0, 2).toCompletableFuture().join();
   ```

4. Convert two registers to a 32-bit value. Read the manual of the device for the word and byte order.

   ```java
   int number = RegisterConversions.toInt32(values, 0, WordOrder.HIGH_WORD_FIRST, RegisterByteOrder.BIG_ENDIAN);
   ```

5. Write.

   ```java
   client.writeSingleRegister(unit, 10, 500).toCompletableFuture().join();
   ```

6. Handle failures. A write that ends with a time-out can be done or not done: read the value to know.

   ```java
   client.writeSingleRegister(unit, 10, 500).whenComplete((ok, failure) -> {
       if (failure instanceof ModbusExceptionResponse refused) {
           log(refused.exceptionCode());
       } else if (failure != null) {
           readBack(unit, 10);
       }
   });
   ```

7. Close the client when you stop.

   ```java
   client.close();
   ```

For the limits and the defaults, read the [client reference](client-reference.md).
