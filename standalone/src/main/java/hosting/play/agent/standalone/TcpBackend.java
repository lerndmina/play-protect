package hosting.play.agent.standalone;

import hosting.play.agent.platform.LocalBackend;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelOption;
import io.netty.channel.ChannelPromise;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.util.concurrent.DefaultThreadFactory;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.concurrent.TimeUnit;

/**
 * Connects every player to the game port of a server running next to the agent over plain TCP, so it works with any
 * server software and version, optionally announcing the player's real address with a PROXY protocol v2 header
 */
public final class TcpBackend implements LocalBackend, AutoCloseable {
    private static final int CONNECT_TIMEOUT_MILLIS = 5_000;
    private static final byte[] SIGNATURE = {
        0x0D, 0x0A, 0x0D, 0x0A, 0x00, 0x0D, 0x0A, 0x51, 0x55, 0x49, 0x54, 0x0A
    };

    private final EventLoopGroup group = new NioEventLoopGroup(
        Math.clamp(Runtime.getRuntime().availableProcessors(), 1, 4),
        new DefaultThreadFactory("playhosting-local", true)
    );

    private final InetSocketAddress target;
    private final boolean proxyProtocol;

    /**
     * @param target the game port of the server, for example {@code 127.0.0.1:25565}
     * @param proxyProtocol whether to send a PROXY protocol v2 header with the player's address before any game data
     */
    public TcpBackend(InetSocketAddress target, boolean proxyProtocol) {
        this.target = target;
        this.proxyProtocol = proxyProtocol;
    }

    @Override
    public ChannelFuture connect(InetSocketAddress client, ChannelHandler handler) {
        final ChannelFuture connect = new Bootstrap()
            .group(this.group)
            .channel(NioSocketChannel.class)
            .option(ChannelOption.TCP_NODELAY, true)
            .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, CONNECT_TIMEOUT_MILLIS)
            .handler(handler)
            .connect(this.target);

        if (!this.proxyProtocol) return connect;

        final Channel channel = connect.channel();
        final ChannelPromise promise = channel.newPromise();

        connect.addListener((ChannelFuture connected) -> {
            if (!connected.isSuccess()) {
                promise.tryFailure(connected.cause());
                return;
            }

            final ByteBuf header = header(channel, client, (InetSocketAddress) channel.remoteAddress());
            channel.writeAndFlush(header).addListener((ChannelFuture written) -> {
                if (written.isSuccess()) {
                    promise.trySuccess();
                    return;
                }

                promise.tryFailure(written.cause());
                channel.close();
            });
        });

        return promise;
    }

    /**
     * Encodes a PROXY protocol v2 header, both addresses are sent in the family of the player's address
     */
    private static ByteBuf header(Channel channel, InetSocketAddress source, InetSocketAddress destination) {
        final InetAddress from = source.getAddress();
        final boolean ipv4 = from instanceof Inet4Address;
        final byte[] to = sameFamily(destination.getAddress(), ipv4);

        final ByteBuf header = channel.alloc().buffer(16 + (ipv4 ? 12 : 36));
        header.writeBytes(SIGNATURE);
        header.writeByte(0x21); // version 2, PROXY command
        header.writeByte(ipv4 ? 0x11 : 0x21); // TCP over IPv4 or IPv6
        header.writeShort(ipv4 ? 12 : 36);
        header.writeBytes(from.getAddress());
        header.writeBytes(to);
        header.writeShort(source.getPort());
        header.writeShort(destination.getPort());

        return header;
    }

    private static byte[] sameFamily(InetAddress address, boolean ipv4) {
        final byte[] raw = address.getAddress();
        if (ipv4 == (address instanceof Inet4Address)) return raw;

        if (!ipv4) {
            final byte[] mapped = new byte[16];
            mapped[10] = (byte) 0xFF;
            mapped[11] = (byte) 0xFF;
            System.arraycopy(raw, 0, mapped, 12, 4);
            return mapped;
        }

        try {
            final InetAddress unmapped = InetAddress.getByAddress(raw);
            if (unmapped instanceof Inet4Address) return unmapped.getAddress();
        } catch (UnknownHostException ignored) {
            // falls through to the unspecified address
        }

        return new byte[4];
    }

    @Override
    public void close() {
        this.group.shutdownGracefully(0, 1, TimeUnit.SECONDS);
    }
}
