package dev.subframe;

import org.polyfrost.oneconfig.api.config.v1.ConfigEntrypoint;

/** OneConfig's config entrypoint: runs after every mod (and so Aurender's settings) has loaded, and builds the page. */
public final class AurenderConfigEntry implements ConfigEntrypoint {
    @Override
    public void registerConfigs(Context context) {
        new AurenderConfig();
    }
}
