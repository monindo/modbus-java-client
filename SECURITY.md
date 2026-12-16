# Security policy

## Report a vulnerability

Send an e-mail to [dev@monindo.com](mailto:dev@monindo.com). Do not open a public issue for a vulnerability
that has no fix yet.

Include in your report:

1. The repository and the version.
2. What an attacker can do, and what access the attacker needs.
3. The steps, a packet capture or a test that shows the problem.
4. The name to credit, if you want one.

Do not test on equipment or an installation that you do not own. Remove addresses, keys and process data of your
site from captures.

One report is enough for modbus-java-common, modbus-java-client, modbus-java-server and modbus-java-serial: the same
team maintains them.

## What happens next

The maintainers reproduce the problem and find the affected versions. They publish a new version with the fix, and
describe the vulnerability in its release notes. Please keep the details private until then.

## Supported versions

The latest release receives security fixes.

## What is a vulnerability

Examples:

- A message from the network or the serial line stops the library, or uses memory, threads or time without a limit.
- A setting documented in `docs/` does not protect as described.
- The server admits a client or executes a write that its policies must refuse.
- The client sends a write request more than once.
- Modbus/TCP Security accepts a peer that its certificate settings must refuse.
- A private key or a password appears in a log, an event or an exception.

Plain Modbus TCP and Modbus on a serial line have no authentication and no encryption. A CRC or an LRC finds
transmission errors. It does not stop an attacker. That a host on the network or a device on the line can read the
traffic or send a request is a limit of the protocol, not a vulnerability of this library. Use Modbus/TCP Security, a
segmented network and a firewall, and protect the serial lines physically.

This library has no certification and claims no conformity to a security standard.
