# Changelog

The changes in each released version of this library, the most recent first. Each version also has a release page on
GitHub, with how to get the files and how to verify them.

## 0.2.2 - 2026-12-30

- The code of the library did not change since 0.2.1.
- Security: with RTU or ASCII frames over TCP, a peer that does not stop sending can no longer hold the client.
- The library now brings modbus-common 0.2.2. Its
  [release notes](https://github.com/monindo/modbus-java-common/releases/tag/v0.2.2) give the changes.

## 0.2.1 - 2026-12-27

- The code of the library did not change since 0.2.0.
- The library now brings modbus-common 0.2.1. Its correction is for a server on a shared RTU line, not for a client. Its
  [release notes](https://github.com/monindo/modbus-java-common/releases/tag/v0.2.1) give the changes.
- Documentation: the compatibility page now gives the correct Java version of the tests, Java 21.
- Documentation: the issue form for protocol anomalies takes the anomaly report only. Send a report of `modbus probe` by
  e-mail: it holds the address and the values of a device.

## 0.2.0 - 2026-12-25

- Units: `client.unit(…)` returns a `ModbusUnit`. `UnitOptions` sets its response time limit, read retries, tolerances and
  write functions. The view reads and writes points.
- Writes: `writeVerified` writes a point once, then reads it back. If the device holds another value, or the read fails, it
  gives a `WriteNotVerifiedException`.
- Writes: `RegisterWrites` is for a device that has only function 06 or only function 16. It applies to the writes of
  points.
- Writes: a point that is one bit of a register is written with function 22. This is off until you set `maskWrite(true)`.
- Reads: a `ReadPlan` groups up to 10,000 points in few requests. You set the largest gap, the largest request, and the
  addresses where a request must stop.
- Poller: `Poller.of(ModbusUnit)` uses the settings of a unit. `maxBlock` limits the size of a request.
- Poller, behaviour: after a time-out or an exception 0A or 0B, the unit gets no more requests in that cycle. Set
  `stopWhenSilent(false)` for the earlier behaviour.
- Poller, behaviour: `Poller.read` returns the samples in the order of the points that you gave. `Sample` has two more
  components, and the earlier constructor stays.
- Serial line: `SerialLines` shares one port between several users, each with its own lease. It refuses a user that asks
  for other line settings.
- Serial line: new settings are `silenceBeforeRequest`, and `localEcho` for an adapter that returns the bytes that it
  sends.
- Serial line, behaviour: RTU refuses 7 data bits with an `IllegalArgumentException`. A serial line now uses one platform
  thread.
- Connection: `responseTimeout` starts when the request is sent. `addressResolver` gives the address of a TCP server.
- Connection, behaviour: the delay before a reconnection has a random part of 0.2 by default. Set it with
  `reconnectJitter`.
- Connection, behaviour: with `autoReconnect`, the next request tries again after a first `connect()` that failed.
- Failures: they tell if the request was sent and what came back. `ModbusClient.await(…)` throws the `ModbusException`
  itself.
- Statistics and events now name the unit.
- Security: a write that was cancelled or timed out while the connection opened is not sent. A write that waits when the
  client closes is not sent.
- Correction: the blocked write of a cancelled request no longer stops the client. `close()` no longer waits for it with
  TLS.
- Correction: an unchecked exception of a serial channel or of a reconnection fails the request. Before, it could stop the
  client.
- Correction: cancelled requests that get no answer now count when the client looks for a silent connection.
- Tests: Modbus/TCP Security is now tested with two third-party products, simonvetter/modbus 1.6.4 and OpenSSL 3.5.10.
- Documentation: the pages have a new structure and new addresses. There is a new tutorial, and there are guides for the
  new functions.

## 0.1.3 - 2026-12-22

- New package `com.monindo.protocol.modbus.client.poll`. `Poller` reads points on a schedule, with one period for each
  group of points.
- The poller merges adjacent points into one request. By default, it reads no address outside your points.
- You get each result, or only the changes. A failure gives failed samples, and the polling continues.
- The poller writes a point with function 05, 06 or 16. The client sends each write once.
- Named points and CSV point maps come from modbus-common 0.1.3. The new page "Poller reference" describes the poller.
- A retry of a read on a serial line is now always sent.
- A late failure or time-out of an earlier attempt no longer sends a read twice, or ends a newer attempt.
- When a connection fails, the `ModbusConnectionException` now gives the cause.
- After `close()`, your `DiagnosticListener` still gets the waiting events. The library no longer interrupts it.
- A second `ModbusTls` build now fails with `IllegalStateException`. Call `identity(...)` again before you build again.
- The issue form for protocol anomalies also accepts a probe report of the `modbus` command-line tool.
- The library is now published in the Maven repository https://maven.monindo.com. Add this repository to your build.
- The README links to the API documentation and the SBOM, and tells how to verify a file.

## 0.1.2 - 2026-12-19

- New builder option `anomalyReports(boolean)`, off by default. The client then logs one line on the logger
  `com.monindo.protocol.modbus.anomaly` for each anomaly in the responses that it refuses. It logs the same anomaly
  again at most once an hour, and at most 10 lines a minute.
- A report covers a response that does not decode, has bytes after its end, does not answer its request, or comes from
  another unit. It also covers an MBAP header with another protocol id, or one that the client cannot read.
- The diagnostic event and the failure of the request give the report id. The failure is a `DecodeException` or a
  `ModbusProtocolException`, as in 0.1.1.
- To name the device in a report, the client keeps the identification that the application read with
  `readDeviceIdentification`. It sends no request for it.
- The new guide "Report a protocol anomaly" and a GitHub issue form help you send a report.
- Security: a report holds the request and the response. In these frames, it removes device identification texts,
  file record contents and device-specific data. It removes the address of the device. Register addresses and values
  stay.
- Security: an unexpected exception in a decoder now also gives a `MALFORMED_FRAME` event. Its report asks you to send it
  privately, not in a public issue.
- Breaking, from modbus-common 0.1.2: it removes `RegisterConversions` and `RegisterByteOrder`, and `WordOrder` has new
  constants. The guide "Read and write data" uses the typed getters and the builder of `RegisterValues`.
- API documentation: `ModbusClient` describes its lifecycle, its operations, its failures and its threads. Each method
  gives its ranges and exceptions. The examples compile with the tests.
- API documentation: links to the types of modbus-common go to its API documentation on javadoc.io. The footer names
  the AGPL licence.
- Security: GitHub no longer builds the files for Maven Central and no longer records their build provenance. The
  repository has no GitHub workflow now.
- A new `CHANGELOG.md` lists the changes of each version. The README links to it.
- Build: `mvn -B install` now also makes the API documentation. A missing or broken documentation comment fails the
  build.

## 0.1.1 - 2026-12-16

- No change to the code or the tests. The client behaves as in 0.1.0.
- Maven Central has the library. Add `com.monindo.protocol:modbus-client:0.1.1` to your build. It brings modbus-common
  0.1.1 with it.
- The POM gives the project page and the developer, as Maven Central requires.
- The README shows the dependency for Maven and for Gradle.
- A GitHub workflow builds and tests the release tag on Java 21, and makes the files for Maven Central. GitHub records
  the build provenance of each jar.

## 0.1.0 - 2026-12-16

- First public release.
- Modbus TCP, Modbus/TCP Security, and RTU or ASCII on a serial line or through a TCP or UDP gateway.
- Every public function code, with time-outs, pipelining on TCP and reconnection.
- The client never sends a write twice.
- Strict by default. Opt-in tolerances accept known faults of devices, and the log line names the builder flag to add.
- Security: every queue, count and decoder has a limit.
