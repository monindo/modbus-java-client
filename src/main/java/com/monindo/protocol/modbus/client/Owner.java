package com.monindo.protocol.modbus.client;

/** Who sends requests on a client that several users share. When it closes, its requests fail and the others go on. */
final class Owner {

    private volatile boolean closed;

    boolean isClosed() {
        return closed;
    }

    void close() {
        closed = true;
    }
}
