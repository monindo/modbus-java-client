# Connect with TLS

This guide shows how to use Modbus/TCP Security. You need a key store with your certificate and a trust store with the
authority of the server.

1. Load the key stores.

   ```java
   KeyStore identity = KeyStore.getInstance(new File("client.p12"), password);
   KeyStore trust = KeyStore.getInstance(new File("trust.p12"), password);
   ```

2. Build the TLS settings. Erase your password array afterwards.

   ```java
   ModbusTls tls = ModbusTls.builder().identity(identity, password).trust(trust).build();
   Arrays.fill(password, '\0');
   ```

3. Create the client. The default port becomes 802.

   ```java
   ModbusClient client = ModbusClient.tcp("plc.example.org").tls(tls).anomalyReports(true).build();
   ```

4. Connect.

The name that you give must be in the certificate of the server. If a connection fails, look for the event
`TLS_HANDSHAKE_FAILED`. The client never falls back to plain Modbus.
