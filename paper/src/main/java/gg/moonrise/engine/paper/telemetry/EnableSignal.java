package gg.moonrise.engine.paper.telemetry;

import gg.moonrise.moss.paper.MossPaper;
import gg.moonrise.moss.spring.Enableable;
import org.bukkit.plugin.Plugin;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.util.concurrent.CompletableFuture;

/**
 * Completes when an Engine plugin that is still loading gets enabled. It lives in the context of the plugin, which
 * enables it like any other component.
 */
final class EnableSignal implements Enableable {

    private static final String BEAN_NAME = "plugin-engine.telemetry.enable-signal";

    private final CompletableFuture<Void> enabled = new CompletableFuture<>();

    private EnableSignal() {
    }

    /**
     * Returns a future that is complete already when the plugin has no context to wait for.
     */
    static CompletableFuture<Void> of(Plugin plugin) {
        AnnotationConfigApplicationContext context = plugin instanceof MossPaper ? MossPaper.CONTEXT : null;
        if (context == null) return CompletableFuture.completedFuture(null);

        ConfigurableListableBeanFactory beans = context.getBeanFactory();
        if (beans.getSingleton(BEAN_NAME) instanceof EnableSignal known) return known.enabled;

        EnableSignal signal = new EnableSignal();
        beans.registerSingleton(BEAN_NAME, signal);
        return signal.enabled;
    }

    @Override
    public void onEnable() {
        enabled.complete(null);
    }
}
