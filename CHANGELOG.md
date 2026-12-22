# Changelog

The changes in each released version of this library, the most recent first. Each version also has a release page on
GitHub, with how to get the files and how to verify them.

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
- The README announces a commercial licence, available from February 2027. This release is under AGPL-3.0-only.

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
