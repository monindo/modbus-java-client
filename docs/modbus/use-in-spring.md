# Use the client in a Spring application

The library does not depend on Spring. It reads no property and no file: your configuration gives every value to the
builder.

1. Declare the client as a bean. Spring calls `close()` when the context stops.

   ```java
   @Bean(destroyMethod = "close")
   ModbusClient plcClient(@Value("${plc.host}") String host) {
       ModbusClient client = ModbusClient.tcp(host).maxPendingRequests(100).anomalyReports(true).build();
       client.connect();
       return client;
   }
   ```

2. To run the callbacks on your executor, give it to the builder with `callbackExecutor`. The client does not shut it
   down.

3. To record events, give a `DiagnosticListener` that writes to your logger.

A request that you send before the connection is open fails at once. Return the stage of `connect()` to the code that
must wait for it.
