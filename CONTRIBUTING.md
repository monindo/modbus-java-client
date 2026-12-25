# Build modbus-java-client and report issues

## Build from source

You need JDK 21 or later and Maven 3.9 or later.

1. Clone `modbus-java-common`, `modbus-java-client`, `modbus-java-server` and `modbus-java-serial` into the same
   parent directory.
2. In `modbus-java-common`, run `mvn -B install`.
3. In `modbus-java-client`, run `mvn -B verify`.

The build compiles the code, runs the tests, measures the test coverage and runs SpotBugs. A failure in one of
these steps stops the build.

## Run the tests

Run `mvn -B verify` in the repository.

- The tests do not need a network. They use the loopback interface only.
- The test data is in the test directories and in the modbus-java-common test-jar. Do not edit these files: they
  are copies of the project's reference data, and the next release replaces them.
- Some tests check the project's own records, which are not part of the source release. The build reports these
  tests as skipped.

## Report a bug or ask for a feature

Open an issue in the GitHub repository. For a bug, give:

1. The version of the library and of Java.
2. What you did, what you expected and what happened.
3. The device or software at the other end, and a packet capture if you have one. Remove addresses, keys and process
   data of your site.

For a frame that the client refuses, an anomaly report is better than a capture. Read
[Report a protocol anomaly](docs/how-to/report-a-protocol-anomaly.md).

For a vulnerability, do not open an issue. Read [SECURITY.md](SECURITY.md).

## Code contributions

The project does not accept code contributions. Pull requests are closed without a review. Describe the problem or
the feature in an issue instead.
