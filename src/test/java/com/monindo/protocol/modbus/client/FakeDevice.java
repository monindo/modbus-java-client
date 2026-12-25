package com.monindo.protocol.modbus.client;

import com.monindo.protocol.modbus.codec.Mbap;
import com.monindo.protocol.modbus.transport.MbapStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** A small Modbus TCP device with one {@link FakeSlave} for all units. */
public final class FakeDevice extends FakeSlave implements AutoCloseable {

    private final ServerSocket server;
    private final List<Socket> connections = new CopyOnWriteArrayList<>();

    public FakeDevice() throws IOException {
        server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        Thread.ofVirtual().start(() -> {
            try {
                while (true) {
                    Socket socket = server.accept();
                    connections.add(socket);
                    Thread.ofVirtual().start(() -> serve(socket));
                }
            } catch (IOException closed) {
                // The test ended.
            }
        });
    }

    public int port() {
        return server.getLocalPort();
    }

    public void drop() throws IOException {
        for (Socket socket : connections) {
            socket.close();
        }
    }

    private void serve(Socket socket) {
        try {
            MbapStream stream = new MbapStream(socket, Duration.ZERO, Duration.ofSeconds(10));
            for (Mbap.Frame frame = stream.next(); frame != null; frame = stream.next()) {
                byte[] answer = answer(frame.header().unitId().value(), frame.pdu().toByteArray());
                if (answer != null) {
                    socket.getOutputStream().write(Mbap.encode(frame.header().transactionId(),
                            frame.header().unitId(), answer));
                }
            }
        } catch (IOException closed) {
            // The client or the test closed the connection.
        }
    }

    @Override
    public void close() throws IOException {
        server.close();
        drop();
    }
}
