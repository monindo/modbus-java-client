# Report a protocol anomaly

A protocol anomaly is a response that the client cannot decode, or a response that does not answer its request.
Either the device or the client is at fault. Use this guide to log these anomalies and to send one to the maintainers
of the client. They can then find the cause, and fix the client when it is at fault.

## Turn on the reports

Set `anomalyReports(true)` on the builder:

```java
ModbusClient client = ModbusClient.tcp("192.0.2.10")
        .anomalyReports(true)
        .build();
```

The client then writes one line for each anomaly to the `System.Logger` named `com.monindo.protocol.modbus.anomaly`,
at level `WARNING`. The client sends nothing to the network or to the maintainers.

## Route the lines to your log

By default, `System.Logger` writes to `java.util.logging`. If your application uses another logging framework,
install its `System.Logger` bridge. Do not filter out level `WARNING` of the logger
`com.monindo.protocol.modbus.anomaly`.

## Find the line of an anomaly

Each line starts with `Modbus anomaly report <id>`. One line holds the whole report.

The id also appears in two other places:

- The diagnostic event of the anomaly: its detail ends with `(report <id>)`.
- The failure of the request: the message of its `DecodeException` or `ModbusProtocolException` contains
  `(report <id>)`.

Search the log for the id to find the line.

## Name the device in the report

The line can hold the vendor name, the product code and the revision of the device. The client gets them only from a
`readDeviceIdentification` that your application sends. It sends no request for them itself.

To add them, read the basic identification once after you connect:

```java
client.readDeviceIdentification(unit, 1, 0).toCompletableFuture().join();
```

Do this only if the device supports function 43. Otherwise, give the vendor and the model in the issue.

## Read the line before you send it

The line holds the request and the response, the versions of the library and of Java, and the name of the operating
system.

The client removes from the frames:

- the texts of device identification objects,
- the contents of file records,
- the data of Report Server ID and of function codes that the standard does not define.

The address of the device is not in the line: the client writes `192.0.2.10` or `2001:db8::a` in its place.

Numbers stay in the frames, such as register addresses and values. If one of them must stay private, do not send the
line. Do not change the line: the maintainers check it against its hash.

The [report format](https://github.com/monindo/modbus-java-common/blob/main/docs/reference/anomaly-reports.md) lists
every field.

## Open the issue

1. Search the issues of the client for the signature in the issue title, for example
   `pdu/MALFORMED_FRAME/read-holding-registers/9a3e`. If an issue has it, add your line there as a comment.
2. Otherwise, open the link in the line. It opens the issue form with its title filled in.
3. Paste the whole line into the field "Anomaly report".
4. Give the vendor, the model and the firmware version of the device.
5. Tell what the application asked from the device, and how often the anomaly occurs.
6. Submit the issue.

## Report a possible security issue

Some lines say `possible security issue in the library` and have no issue link. Do not open a public issue for
these lines. Send the line by e-mail, as the [security policy](../../SECURITY.md) tells.

## How often a line appears

- The client writes one line for an anomaly of one device vendor.
- It writes the same anomaly again at most once an hour, with the number of occurrences.
- It writes at most 10 lines in a minute.

A fault that you accept with `tolerate(...)` gives no line. A serial frame with a bad CRC or LRC gives no line.
