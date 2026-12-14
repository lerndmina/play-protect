package hosting.play.agent.standalone;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Asks a Minecraft server for its status with the server list ping every Java edition since 1.7 answers, which is
 * how the standalone agent learns the player count without running inside the server
 */
final class ServerListPing {
    private static final int TIMEOUT_MILLIS = 3_000;
    private static final int MAX_RESPONSE_BYTES = 1 << 20;

    /**
     * A PROXY protocol v2 header with the LOCAL command, telling a server that expects the header this connection is
     * the agent's own rather than a player's
     */
    private static final byte[] PROXY_LOCAL = {
        0x0D, 0x0A, 0x0D, 0x0A, 0x00, 0x0D, 0x0A, 0x51, 0x55, 0x49, 0x54, 0x0A, 0x20, 0x00, 0x00, 0x00
    };

    /**
     * The parts of the status the agent uses
     * @param online the players online
     * @param max the player slots the server advertises
     * @param version the version name the server advertises, for example {@code 1.20.1} or {@code Paper 1.21.4}
     */
    record Status(int online, int max, @Nullable String version) {}

    private ServerListPing() {}

    /**
     * Pings the server, blocking until it answers
     * @param target the game port of the server
     * @param proxyProtocol whether the server expects a PROXY protocol v2 header first
     * @return the status the server answered with
     * @throws IOException if the server could not be reached or answered with something unexpected
     */
    static Status ping(InetSocketAddress target, boolean proxyProtocol) throws IOException {
        try (final Socket socket = new Socket()) {
            socket.setSoTimeout(TIMEOUT_MILLIS);
            socket.setTcpNoDelay(true);
            socket.connect(new InetSocketAddress(target.getHostString(), target.getPort()), TIMEOUT_MILLIS);

            final DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            if (proxyProtocol) out.write(PROXY_LOCAL);
            out.write(packet(handshake(target)));
            out.write(packet(new byte[] {0x00}));
            out.flush();

            final DataInputStream in = new DataInputStream(socket.getInputStream());
            final int length = readVarInt(in);
            if (length <= 0 || length > MAX_RESPONSE_BYTES) throw new IOException("unexpected status length " + length);

            final int id = readVarInt(in);
            if (id != 0x00) throw new IOException("unexpected status packet " + id);

            final int json = readVarInt(in);
            if (json < 0 || json > MAX_RESPONSE_BYTES) throw new IOException("unexpected status json length " + json);

            final byte[] bytes = in.readNBytes(json);
            if (bytes.length != json) throw new IOException("the status ended early");

            return parse(new String(bytes, StandardCharsets.UTF_8));
        }
    }

    private static Status parse(String json) throws IOException {
        try {
            final JsonObject status = JsonParser.parseString(json).getAsJsonObject();
            final @Nullable JsonObject players = object(status.get("players"));
            final @Nullable JsonObject version = object(status.get("version"));

            final int online = players != null && players.has("online") ? players.get("online").getAsInt() : 0;
            final int max = players != null && players.has("max") ? players.get("max").getAsInt() : 0;
            final @Nullable String name = version != null && version.has("name") ? version.get("name").getAsString() : null;

            return new Status(online, max, name);
        } catch (RuntimeException error) {
            throw new IOException("the server answered with an invalid status", error);
        }
    }

    private static @Nullable JsonObject object(@Nullable JsonElement element) {
        return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
    }

    private static byte[] handshake(InetSocketAddress target) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final DataOutputStream out = new DataOutputStream(bytes);
        final byte[] host = target.getHostString().getBytes(StandardCharsets.UTF_8);

        writeVarInt(out, 0x00); // handshake
        writeVarInt(out, -1); // protocol version, -1 asks for the status of any version
        writeVarInt(out, host.length);
        out.write(host);
        out.writeShort(target.getPort());
        writeVarInt(out, 1); // next state: status

        return bytes.toByteArray();
    }

    private static byte[] packet(byte[] body) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final DataOutputStream out = new DataOutputStream(bytes);

        writeVarInt(out, body.length);
        out.write(body);

        return bytes.toByteArray();
    }

    private static void writeVarInt(DataOutputStream out, int value) throws IOException {
        while ((value & ~0x7F) != 0) {
            out.writeByte((value & 0x7F) | 0x80);
            value >>>= 7;
        }

        out.writeByte(value);
    }

    private static int readVarInt(InputStream in) throws IOException {
        int value = 0;

        for (int position = 0; position < 35; position += 7) {
            final int read = in.read();
            if (read == -1) throw new IOException("the server closed the connection");

            value |= (read & 0x7F) << position;
            if ((read & 0x80) == 0) return value;
        }

        throw new IOException("varint too long");
    }
}
