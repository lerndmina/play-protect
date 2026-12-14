package hosting.play.agent.standalone;

import hosting.play.agent.platform.AgentStorage;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Holds settings given on the command line or in the environment, which are never written anywhere
 */
final class MemoryStorage implements AgentStorage {
    private final String apiUrl;
    private volatile @Nullable String token;
    private volatile boolean enabled = true;

    MemoryStorage(String apiUrl, String token) {
        this.apiUrl = apiUrl;
        this.token = token;
    }

    @Override
    public String apiUrl() {
        return this.apiUrl;
    }

    @Override
    public @Nullable String token() {
        return this.token;
    }

    @Override
    public void saveToken(String token) {
        this.token = token;
    }

    @Override
    public void clearToken() {
        this.token = null;
    }

    @Override
    public boolean enabled() {
        return this.enabled;
    }

    @Override
    public void saveEnabled(boolean enabled) {
        this.enabled = enabled;
    }
}
