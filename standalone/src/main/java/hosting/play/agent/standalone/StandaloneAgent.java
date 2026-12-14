package hosting.play.agent.standalone;

import hosting.play.agent.network.Addresses;
import hosting.play.agent.platform.AgentStorage;
import hosting.play.agent.platform.FileStorage;
import hosting.play.agent.tunnel.AgentState;
import hosting.play.agent.tunnel.TunnelAgent;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs the tunnel agent as its own process next to a server of any software and version, forwarding every player to
 * the server's game port over TCP
 */
public final class StandaloneAgent {
    private static final String DEFAULT_API_URL = "https://tunnel.play.hosting";
    private static final long WATCH_INTERVAL_SECONDS = 5;

    private static final String USAGE = """
        Usage: playhosting-standalone [options]

          --dir <path>          server directory holding .play/data.json (default: current directory)
                                env PLAY_PROTECT_DIR
          --backend <host:port> game port players are forwarded to (default: 127.0.0.1:$SERVER_PORT, else
                                127.0.0.1:25565), env PLAY_PROTECT_BACKEND
          --token <token>       tunnel token, instead of the one in .play/data.json, env PLAY_PROTECT_TOKEN
          --api-url <url>       protect API used with --token (default: https://tunnel.play.hosting),
                                env PLAY_PROTECT_API_URL
          --proxy-protocol      send a PROXY protocol v2 header with the player's real address before any
                                game data, off by default, only for servers set up to expect it (for
                                example Paper proxy-protocol or Velocity haproxy-protocol),
                                env PLAY_PROTECT_PROXY_PROTOCOL=true
          --create-tunnel       create an anonymous tunnel if no token is configured, saved to
                                .play/data.json, env PLAY_PROTECT_CREATE_TUNNEL=true
          --help                show this help
        """;

    private StandaloneAgent() {}

    public static void main(String[] args) throws InterruptedException {
        final Map<String, String> options;
        try {
            options = parse(args);
        } catch (IllegalArgumentException error) {
            System.err.println(error.getMessage());
            System.err.print(USAGE);
            System.exit(2);
            return;
        }

        if (options.containsKey("help")) {
            System.out.print(USAGE);
            return;
        }

        final Logger logger = LoggerFactory.getLogger("PlayProtect");
        final Path directory = Path.of(option(options, "dir", "PLAY_PROTECT_DIR", ".")).toAbsolutePath().normalize();
        final boolean proxyProtocol = flag(options, "proxy-protocol", "PLAY_PROTECT_PROXY_PROTOCOL");
        final boolean createTunnel = flag(options, "create-tunnel", "PLAY_PROTECT_CREATE_TUNNEL");

        final InetSocketAddress target;
        try {
            target = Addresses.unresolved(option(options, "backend", "PLAY_PROTECT_BACKEND", defaultBackend()));
        } catch (IllegalArgumentException error) {
            logger.error("Invalid backend address: {}", error.getMessage());
            System.exit(2);
            return;
        }

        final @Nullable String token = option(options, "token", "PLAY_PROTECT_TOKEN", null);
        final AgentStorage storage;
        final @Nullable Path watched;

        if (token != null && !token.isBlank()) {
            storage = new MemoryStorage(option(options, "api-url", "PLAY_PROTECT_API_URL", DEFAULT_API_URL), token.trim());
            watched = null;
        } else {
            storage = new FileStorage(directory, logger);
            watched = directory.resolve(".play").resolve("data.json");

            if (storage.token() == null && !createTunnel) {
                logger.error(
                    "No tunnel token in {} and none given with --token, refusing to create a tunnel (use --create-tunnel to allow it)",
                    watched
                );
                System.exit(1);
                return;
            }

            if (storage.token() == null) storage.saveEnabled(true);
        }

        final ScheduledExecutorService background = Executors.newSingleThreadScheduledExecutor(runnable -> {
            final Thread thread = new Thread(runnable, "playhosting-standalone");
            thread.setDaemon(true);
            return thread;
        });

        final StandalonePlatform platform = new StandalonePlatform(logger, storage, target, proxyProtocol, version(), background);
        final ServerListPing.@Nullable Status status = platform.probe();
        if (status == null) {
            logger.warn("The server at {} is not answering server list pings yet, players are forwarded once it does", address(target));
        } else {
            logger.info("Found {} at {} ({}/{} players)", status.version(), address(target), status.online(), status.max());
        }

        final TcpBackend backend = new TcpBackend(target, proxyProtocol);
        final TunnelAgent agent = new TunnelAgent(platform, backend);
        final CountDownLatch stopped = new CountDownLatch(1);

        agent.onStateChange(state -> {
            if (state == AgentState.CONNECTED) {
                logger.info("Tunnel connected, forwarding players to {}{}", address(target), proxyProtocol ? " with PROXY protocol v2" : "");
            }
        });

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            logger.info("Stopping the tunnel");
            agent.shutdown();
            backend.close();
            stopped.countDown();
        }, "playhosting-shutdown"));

        if (!storage.enabled()) {
            logger.warn("The tunnel is disabled in {}, waiting for it to be enabled", watched);
        }

        agent.start();
        if (watched != null) watch(background, watched, storage, agent, logger);

        stopped.await();
    }

    /**
     * Reloads the settings whenever the panel or a user rewrites {@code .play/data.json}, so a new token or a stopped
     * tunnel applies without restarting the server. Only a change to the settings themselves counts, so the agent
     * saving a token it created, or rewriting the same settings, does not reconnect the tunnel
     */
    private static void watch(ScheduledExecutorService executor, Path file, AgentStorage storage, TunnelAgent agent, Logger logger) {
        final FileTime[] seen = {modified(file)};

        executor.scheduleWithFixedDelay(() -> {
            try {
                final @Nullable FileTime current = modified(file);
                if (Objects.equals(current, seen[0])) return;

                seen[0] = current;

                // the storage holds what the agent last read or wrote itself, so the file only differs from it once
                // someone else changed it
                final Settings before = Settings.of(storage);
                storage.reload();

                final Settings settings = Settings.of(storage);
                if (settings.equals(before)) return;

                if (settings.enabled()) {
                    logger.info("{} changed, reconnecting", file);
                    agent.reload();
                } else if (agent.state() != AgentState.STOPPED) {
                    logger.info("{} changed, the tunnel is disabled", file);
                    agent.disable();
                }
            } catch (RuntimeException error) {
                logger.warn("Failed to apply the changed settings in {}", file, error);
            }
        }, WATCH_INTERVAL_SECONDS, WATCH_INTERVAL_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * The settings that decide how the tunnel connects, compared to tell a real change from a rewrite
     */
    private record Settings(String apiUrl, @Nullable String token, boolean enabled) {
        static Settings of(AgentStorage storage) {
            return new Settings(storage.apiUrl(), storage.token(), storage.enabled());
        }
    }

    private static @Nullable FileTime modified(Path file) {
        try {
            return Files.getLastModifiedTime(file);
        } catch (IOException error) {
            return null;
        }
    }

    private static String defaultBackend() {
        final @Nullable String port = System.getenv("SERVER_PORT");
        return "127.0.0.1:" + (port == null || port.isBlank() ? "25565" : port.trim());
    }

    private static String address(InetSocketAddress address) {
        return address.getHostString() + ":" + address.getPort();
    }

    private static String version() {
        try (final @Nullable InputStream in = StandaloneAgent.class.getResourceAsStream("/playhosting-standalone.properties")) {
            if (in == null) return "unknown";

            final Properties properties = new Properties();
            properties.load(in);
            return properties.getProperty("version", "unknown");
        } catch (IOException error) {
            return "unknown";
        }
    }

    private static Map<String, String> parse(String[] args) {
        final Map<String, String> options = new HashMap<>();

        for (int index = 0; index < args.length; index++) {
            final String arg = args[index];
            if (!arg.startsWith("--")) throw new IllegalArgumentException("Unexpected argument " + arg);

            final String name = arg.substring(2);
            final int equals = name.indexOf('=');
            if (equals >= 0) {
                options.put(name.substring(0, equals), name.substring(equals + 1));
                continue;
            }

            switch (name) {
                case "help", "proxy-protocol", "create-tunnel" -> options.put(name, "true");
                case "dir", "backend", "token", "api-url" -> {
                    if (index + 1 >= args.length) throw new IllegalArgumentException("Missing value for " + arg);
                    options.put(name, args[++index]);
                }
                default -> throw new IllegalArgumentException("Unknown option " + arg);
            }
        }

        return options;
    }

    private static @Nullable String option(Map<String, String> options, String name, String env, @Nullable String fallback) {
        final @Nullable String value = options.get(name);
        if (value != null) return value;

        final @Nullable String environment = System.getenv(env);
        if (environment != null && !environment.isBlank()) return environment;

        return fallback;
    }

    private static boolean flag(Map<String, String> options, String name, String env) {
        final @Nullable String value = option(options, name, env, "false");
        return Boolean.parseBoolean(Objects.requireNonNull(value).toLowerCase(Locale.ROOT));
    }
}
