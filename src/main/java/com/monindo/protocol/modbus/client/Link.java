package com.monindo.protocol.modbus.client;

import java.io.IOException;

/** A way to a server. It takes requests and ends them through the {@link Core}. */
interface Link extends AutoCloseable {

    /**
     * Opens the connection or the line. The link takes requests from then on, also if this fails: the next request can
     * then open it.
     */
    void connect() throws IOException;

    /** Takes a request. It never blocks. */
    void submit(Pending<?> pending);

    /** Takes a request that goes before all those that wait. It never blocks. */
    void submitFirst(Pending<?> pending);

    /** The request got no answer in time. */
    void timedOut(Pending<?> pending);

    /** The application cancelled the request: forget it. */
    void abandon(Pending<?> pending);

    boolean isConnected();

    @Override
    void close();
}
