package hosting.play.agent.standalone;

import hosting.play.agent.platform.AgentPlatform;
import hosting.play.agent.platform.AgentStorage;
import hosting.play.agent.platform.PlayerCount;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.slf4j.Logger;

/**
 * Exposes a server the agent only reaches over the network, learning its player count with a server list ping
 */
final class StandalonePlatform implements AgentPlatform {
    private final Logger logger;
    private final AgentStorage storage;
    private final InetSocketAddress target;
    private final boolean proxyProtocol;
    private final String version;
    private final Executor pinger;

    private volatile @Nullable String serverVersion;

    StandalonePlatform(Logger logger, AgentStorage storage, InetSocketAddress target, boolean proxyProtocol, String version, Executor pinger) {
        this.logger = logger;
        this.storage = storage;
        this.target = target;
        this.proxyProtocol = proxyProtocol;
        this.version = version;
        this.pinger = pinger;
    }

    @Override
    public String software() {
        final String server = Objects.requireNonNullElse(this.serverVersion, "unknown").replace(' ', '_');
        return "standalone/" + server + " playhosting-agent/" + this.version;
    }

    @Override
    public Logger logger() {
        return this.logger;
    }

    @Override
    public AgentStorage storage() {
        return this.storage;
    }

    @Override
    public int tunnelTtl() {
        return 72;
    }

    @Override
    public boolean replacesInvalidTunnel() {
        return false;
    }

    @Override
    public void maxPlayers(@Nullable Integer limit) {
        if (limit == null) return;

        this.logger.info(
            "play.hosting set a player limit of {}, the standalone agent cannot enforce it, set max-players on the server instead",
            limit
        );
    }

    @Override
    public CompletionStage<PlayerCount> players() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                final ServerListPing.Status status = ServerListPing.ping(this.target, this.proxyProtocol);
                this.serverVersion = status.version();

                return new PlayerCount(status.online(), 0);
            } catch (IOException error) {
                throw new UncheckedIOException(error);
            }
        }, this.pinger);
    }

    /**
     * Pings the server once, so its version is known before the agent first introduces itself
     * @return the status, or null if the server is not answering yet
     */
    ServerListPing.@Nullable Status probe() {
        try {
            final ServerListPing.Status status = ServerListPing.ping(this.target, this.proxyProtocol);
            this.serverVersion = status.version();
            return status;
        } catch (IOException error) {
            this.logger.debug("Failed to ping the server", error);
            return null;
        }
    }
}
