package com.monindo.protocol.modbus.client;

import java.io.IOException;
import java.net.InetAddress;

/**
 * Chooses the address of each TCP connection. With it, an application applies its own network rules: for example, it
 * refuses an address outside the network of the devices.
 *
 * {@snippet class=JavadocSnippetsTest region=address-resolver}
 *
 * <p>The client calls it for each connection, also when it opens a lost connection again. It connects to the address that
 * this method gives and to no other, so a name that changes its address later cannot go around the rule. With TLS, the
 * client still checks the certificate against the host name.
 *
 * <p>The client calls it on a virtual thread. The {@linkplain ModbusClient.Builder#connectTimeout(java.time.Duration)
 * connect time limit} does not stop it, so do not wait without a limit. The requests that wait still end in time.
 *
 * @see ModbusClient.Builder#addressResolver(AddressResolver)
 */
@FunctionalInterface
public interface AddressResolver {

    /**
     * Gives the address to connect to, or refuses the connection.
     *
     * @param host the host name or address that the builder got
     * @return the address
     * @throws IOException to refuse: the request that needs the connection fails with a
     *                     {@link com.monindo.protocol.modbus.ModbusConnectionException}, and this exception is its cause
     */
    InetAddress resolve(String host) throws IOException;
}
