# modbus-java-client

[![Maven](https://img.shields.io/maven-metadata/v?metadataUrl=https%3A%2F%2Fmaven.monindo.com%2Fcom%2Fmonindo%2Fprotocol%2Fmodbus-client%2Fmaven-metadata.xml&label=maven.monindo.com)](https://maven.monindo.com/com/monindo/protocol/modbus-client/maven-metadata.xml)
[![Javadoc](https://img.shields.io/maven-metadata/v?metadataUrl=https%3A%2F%2Fmaven.monindo.com%2Fcom%2Fmonindo%2Fprotocol%2Fmodbus-client%2Fmaven-metadata.xml&label=Javadoc&color=blue)](https://maven.monindo.com/com/monindo/protocol/modbus-client/0.2.0/javadoc/index.html)
[![SBOM](https://img.shields.io/badge/SBOM-CycloneDX-blue)](https://maven.monindo.com/com/monindo/protocol/modbus-client/0.2.0/modbus-client-0.2.0-cyclonedx.json)
[![Licence](https://img.shields.io/github/license/monindo/modbus-java-client)](LICENSE)
[![Java 21](https://img.shields.io/badge/Java-21%2B-orange)](https://openjdk.org/projects/jdk/21/)

A Modbus client (master) library for Java applications that read and write the data of Modbus devices. It speaks
Modbus TCP, Modbus/TCP Security, and RTU or ASCII on a serial line or through a gateway. It is part of the
[Monindo protocol libraries](#monindo-protocol-libraries).

`com.monindo.protocol:modbus-client` · Java 21 or later · AGPL-3.0-only · no runtime dependency outside the JDK and
modbus-java-common

**Tested against the servers of four independent Modbus implementations, in 9 setups over Modbus TCP, RTU and
ASCII:** 117 of 117 checks pass. See the [compatibility matrix](docs/reference/compatibility.md).

## Good at

- Strict checks of each response: transaction id, unit id, protocol id, function code, byte count, quantity and
  write echo. A faulty response gives an error, not wrong data.
- A write is sent once. Retries apply only to reads, and they are off by default.
- Modbus TCP, Modbus/TCP Security with TLS 1.3 or 1.2, and RTU or ASCII on a serial line or through a TCP or UDP
  gateway.
- Functions 01 to 08, 11, 12, 15 to 17, 20 to 24 and 43, and function codes that the standard does not define.
- An asynchronous, thread-safe API: each operation returns a `CompletionStage` that completes once, within its time
  limit.
- Bounded queues, automatic reconnection, and events and counters for diagnostics.
- Named points: merged block reads, a poller with change callbacks, and writes that are read back.
- Settings for each unit, and one serial port for several users.
- Failures that say if the request was sent, and what a serial line brought in place of an answer.

## Good to know

- Version 0.x: the API can change before 1.0.
- The client was tested with software implementations only, not with physical devices or serial hardware.
- Modbus/TCP Security was tested with simonvetter/modbus and OpenSSL, see [Compatibility](docs/reference/compatibility.md).
- The client refuses a response that breaks the protocol. If it can accept the fault, the log line and the exception
  give the builder flag to add, for example `.tolerate(ClientTolerance.TRAILING_BYTES)`. See
  [Work with a faulty device](docs/how-to/work-with-a-faulty-device.md).
- On a serial line, a reply that comes long after the time limit can look like the answer of the next request. Set
  the request time limit above the slowest reply of the device. See
  [Use a serial line or a gateway](docs/how-to/use-a-serial-line.md).
- To use a serial port of the computer, add [modbus-java-serial](https://github.com/monindo/modbus-java-serial) or
  write your own serial channel.

## Add the dependency

The library is in the Maven repository of Monindo. Add the repository to the `pom.xml` of your project:

```xml
<repositories>
    <repository>
        <id>monindo</id>
        <url>https://maven.monindo.com</url>
    </repository>
</repositories>
```

Then add the dependency:

```xml
<dependency>
    <groupId>com.monindo.protocol</groupId>
    <artifactId>modbus-client</artifactId>
    <version>0.2.0</version>
</dependency>
```

With Gradle:

```kotlin
repositories {
    mavenCentral()
    maven("https://maven.monindo.com")
}

dependencies {
    implementation("com.monindo.protocol:modbus-client:0.2.0")
}
```

The client brings modbus-common with it.

## Quick start

Add `com.monindo.protocol:modbus-client` to your project (see [Add the dependency](#add-the-dependency)).

```java
try (ModbusClient client = ModbusClient.tcp("192.0.2.10").anomalyReports(true).build()) {
    client.connect().toCompletableFuture().join();
    UnitId unit = new UnitId(1);
    RegisterValues values = client.readHoldingRegisters(unit, 0, 10).toCompletableFuture().join();
    float temperature = values.getFloat(0, WordOrder.CDAB);
    client.writeSingleRegister(unit, 100, 1234).toCompletableFuture().join();
}
```

Continue with [Read and write data](docs/how-to/read-and-write.md).

## Documentation

| You want to | Read |
|---|---|
| Connect, read, write and handle failures | [Read and write data](docs/how-to/read-and-write.md) |
| Use Modbus/TCP Security | [Connect with TLS](docs/how-to/connect-with-tls.md) |
| Use RTU or ASCII, or a gateway | [Use a serial line or a gateway](docs/how-to/use-a-serial-line.md) |
| Accept the fault of a device | [Work with a faulty device](docs/how-to/work-with-a-faulty-device.md) |
| Send a protocol anomaly to the maintainers | [Report a protocol anomaly](docs/how-to/report-a-protocol-anomaly.md) |
| Look up operations, settings and failures | [Client reference](docs/reference/client-api.md) |
| Read named points on a schedule, and write them | [Poller reference](docs/reference/poller.md) |
| See the tested servers | [Compatibility](docs/reference/compatibility.md) |
| See every public class and method | [Javadoc](https://maven.monindo.com/com/monindo/protocol/modbus-client/0.2.0/javadoc/index.html) |
| See every page | [Documentation](docs/README.md) |
| See what changed in each version | [Changelog](CHANGELOG.md) |

## Tested with

The client was tested against unmodified third-party projects, each in a container on the test
computer. The serial tests used a pseudo terminal, not serial hardware. No physical device was tested.

- pymodbus 3.16.3: Modbus TCP server, RTU and ASCII slave
- libmodbus 3.2.0: Modbus TCP server, RTU slave
- j2mod 3.4.0: Modbus TCP server, RTU and ASCII slave
- simonvetter/modbus 1.6.4: Modbus TCP and Modbus/TCP Security server
- OpenSSL 3.5.10: TLS server

See the [compatibility matrix](docs/reference/compatibility.md).

## Build

To build the library from the sources, you need JDK 21 or later and Maven 3.9 or later. Clone the repositories side
by side, then install them in this order:

```bash
git clone https://github.com/monindo/modbus-java-common.git
git clone https://github.com/monindo/modbus-java-client.git
cd modbus-java-common && mvn -B install
cd ../modbus-java-client && mvn -B install
```

## Security

Plain Modbus has no authentication and no encryption. Modbus/TCP Security adds TLS with certificates on both sides.
The client sends each write once and checks each response. Use it on a segmented network, and let a firewall restrict
access to the Modbus devices. The project does not claim IEC 62443 compliance or certification.

To report a vulnerability, read [SECURITY.md](SECURITY.md). To report a bug or ask for a feature, read
[CONTRIBUTING.md](CONTRIBUTING.md).

## SBOM and signatures

Each release in the Maven repository has an SBOM, in the CycloneDX format. It lists the library and its dependencies,
with their versions and licences. Read the
[SBOM of the latest release](https://maven.monindo.com/com/monindo/protocol/modbus-client/0.2.0/modbus-client-0.2.0-cyclonedx.json).

Monindo signs each file of a release with its release key. The signature of a file is the file with `.asc` added to
its name, in the same folder. The release key:

- User ID: `Monindo <dev@monindo.com>`
- Fingerprint: `9B89 50E0 AE27 1249 B236  D753 7F60 8781 D422 5E28`

To verify the jar of the latest release, download the jar and its signature, get the key from a key server, then
verify the signature:

```bash
URL=https://maven.monindo.com/com/monindo/protocol/modbus-client/0.2.0
curl -fsSLO "$URL/modbus-client-0.2.0.jar"
curl -fsSLO "$URL/modbus-client-0.2.0.jar.asc"
gpg --keyserver hkps://keys.openpgp.org --recv-keys 9B8950E0AE271249B236D7537F608781D4225E28
gpg --verify modbus-client-0.2.0.jar.asc modbus-client-0.2.0.jar
```

gpg must print `Good signature from "Monindo <dev@monindo.com>"`. If it warns that the key is not certified, make
sure that the fingerprint that it prints is the fingerprint above.

## Monindo protocol libraries

Monindo publishes open-source Java libraries and command-line tools for building and industrial automation protocols.
They share one design: Java 21 or later, no third-party runtime dependency in the core libraries, network writes
refused by a server until the application allows them, and tests against independent third-party implementations.

| Protocol | Shared layer | Client | Server | Command line | Other |
|---|---|---|---|---|---|
| BACnet | [bacnet-java-common](https://github.com/monindo/bacnet-java-common) | [bacnet-java-client](https://github.com/monindo/bacnet-java-client) | [bacnet-java-server](https://github.com/monindo/bacnet-java-server) | [bacnet-cli](https://github.com/monindo/bacnet-cli) (`bacnet`) | |
| EtherNet/IP and CIP | [ethip-java-common](https://github.com/monindo/ethip-java-common) | [ethip-java-client](https://github.com/monindo/ethip-java-client) | [ethip-java-server](https://github.com/monindo/ethip-java-server) | [ethip-cli](https://github.com/monindo/ethip-cli) (`ethip`) | |
| Modbus | [modbus-java-common](https://github.com/monindo/modbus-java-common) | [modbus-java-client](https://github.com/monindo/modbus-java-client) | [modbus-java-server](https://github.com/monindo/modbus-java-server) | [modbus-cli](https://github.com/monindo/modbus-cli) (`modbus`) | [modbus-java-serial](https://github.com/monindo/modbus-java-serial) (serial ports) |
| S7comm | [s7comm-java-common](https://github.com/monindo/s7comm-java-common) | [s7comm-java-client](https://github.com/monindo/s7comm-java-client) | [s7comm-java-server](https://github.com/monindo/s7comm-java-server) | [s7comm-cli](https://github.com/monindo/s7comm-cli) (`s7`) | |

## Licence

AGPL-3.0-only. See [LICENSE](LICENSE) and [NOTICE](NOTICE).

MODBUS is a registered trademark of Schneider Electric USA, Inc., used under licence by the Modbus Organization, Inc.
This project is not affiliated with or endorsed by them.
