//
// MIT License
//
// Copyright (c) 2024 Incendo
//
// Permission is hereby granted, free of charge, to any person obtaining a copy
// of this software and associated documentation files (the "Software"), to deal
// in the Software without restriction, including without limitation the rights
// to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
// copies of the Software, and to permit persons to whom the Software is
// furnished to do so, subject to the following conditions:
//
// The above copyright notice and this permission notice shall be included in all
// copies or substantial portions of the Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
// IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
// FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
// AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
// LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
// OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
// SOFTWARE.
//
package gg.moonrise.engine.commands.paper;

import com.mojang.brigadier.tree.LiteralCommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import gg.moonrise.engine.commands.bukkit.internal.BukkitBrigadierMapper;
import gg.moonrise.engine.commands.bukkit.internal.BukkitHelper;
import gg.moonrise.engine.commands.paper.internal.PaperInternals;
import io.papermc.paper.command.brigadier.CommandRegistrationFlag;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.lifecycle.event.registrar.ReloadableRegistrarEvent;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.incendo.cloud.Command;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.SenderMapper;
import org.incendo.cloud.brigadier.BrigadierManagerHolder;
import org.incendo.cloud.brigadier.CloudBrigadierCommand;
import org.incendo.cloud.brigadier.CloudBrigadierManager;
import org.incendo.cloud.brigadier.permission.BrigadierPermissionChecker;
import org.incendo.cloud.component.CommandComponent;
import org.incendo.cloud.internal.CommandNode;
import org.incendo.cloud.internal.CommandRegistrationHandler;

@SuppressWarnings("UnstableApiUsage")
final class ModernPaperBrigadier<C> implements CommandRegistrationHandler<C>, BrigadierManagerHolder<C, CommandSourceStack> {
    private final CommandManager<C> manager;
    private final Runnable lockRegistration;
    private final PluginMetaHolder metaHolder;
    private final CloudBrigadierManager<C, CommandSourceStack> brigadierManager;
    // Nodes this manager registered, by root name and then by label
    private final Map<String, Map<String, com.mojang.brigadier.tree.CommandNode<CommandSourceStack>>> registeredNodes = new ConcurrentHashMap<>();
    private final Set<Command<C>> registeredCommands = new HashSet<>();
    private volatile @Nullable Commands commands;

    ModernPaperBrigadier(
        final CommandManager<C> manager,
        final PluginMetaHolder metaHolder,
        final SenderMapper<CommandSourceStack, C> senderMapper,
        final Runnable lockRegistration
    ) {
        this.manager = manager;
        this.lockRegistration = lockRegistration;
        this.metaHolder = metaHolder;
        this.brigadierManager = new CloudBrigadierManager<>(this.manager, senderMapper);

        new BukkitBrigadierMapper<>(Logger.getLogger(this.metaHolder.owningPluginMeta().getName()), this.brigadierManager)
            .registerBuiltInMappings();
    }

    void registerPlugin(final Plugin plugin) {
        plugin.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, this::register);
    }

    void registerBootstrap(final BootstrapContext context) {
        context.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, this::register);
    }

    private void register(final ReloadableRegistrarEvent<Commands> event) {
        this.lockRegistration.run(); // Lock registration once event is called

        final Commands commands = event.registrar();
        this.commands = commands;

        this.registeredNodes.clear();
        for (final CommandNode<C> rootNode : this.manager.commandTree().rootNodes()) {
            this.registerCommand(commands, rootNode);
        }
    }

    private void registerCommand(final Commands commands, final CommandNode<C> rootNode) {
        final Set<String> registered = commands.registerWithFlags(
            this.metaHolder.owningPluginMeta(),
            this.createRootNode(rootNode, rootNode.component().name()),
            this.findBukkitDescription(rootNode),
            new ArrayList<>(rootNode.component().alternativeAliases()),
            new HashSet<>(Collections.singletonList(CommandRegistrationFlag.FLATTEN_ALIASES))
        );
        final RootCommandNode<CommandSourceStack> root = commands.getDispatcher().getRoot();
        final Map<String, com.mojang.brigadier.tree.CommandNode<CommandSourceStack>> nodes = new HashMap<>();
        for (final String label : registered) {
            nodes.put(label, root.getChild(label));
        }
        this.registeredNodes.put(rootNode.component().name(), nodes);
    }

    private LiteralCommandNode<CommandSourceStack> createRootNode(final CommandNode<C> rootNode, final String label) {
        final BrigadierPermissionChecker<C> permissionChecker = (sender, permission) -> {
            // We need to check that the command still exists...
            if (this.manager.commandTree().getNamedNode(rootNode.component().name()) == null) {
                return false;
            }

            return this.manager.testPermission(sender, permission).allowed();
        };
        return this.brigadierManager.literalBrigadierNodeFactory().createNode(
            label,
            rootNode,
            new CloudBrigadierCommand<>(
                this.manager,
                this.brigadierManager,
                command -> BukkitHelper.stripNamespace(this.metaHolder.owningPluginMeta().getName(), command)
            ),
            permissionChecker
        );
    }

    private String findBukkitDescription(final CommandNode<C> node) {
        if (node.command() != null) {
            return BukkitHelper.description(node.command());
        }
        for (final CommandNode<C> child : node.children()) {
            final @Nullable String result = this.findBukkitDescription(child);
            if (result != null) {
                return result;
            }
        }
        return null;
    }

    @Override
    public boolean hasBrigadierManager() {
        return true;
    }

    @Override
    public @NonNull CloudBrigadierManager<C, CommandSourceStack> brigadierManager() {
        return this.brigadierManager;
    }

    @Override
    public boolean registerCommand(final @NonNull Command<C> command) {
        if (!this.registeredCommands.add(command)) {
            return true;
        }
        final @Nullable Commands commands = this.commands;
        if (commands == null) {
            return true;
        }

        // Paper converts nodes when they are registered and does not see children added afterwards,
        // so a root that is already registered has to be registered again.
        final String label = command.rootComponent().name();
        this.modifyRegistered(commands, () -> {
            final Map<String, com.mojang.brigadier.tree.CommandNode<CommandSourceStack>> previous =
                this.registeredNodes.getOrDefault(label, Map.of());
            final Map<String, com.mojang.brigadier.tree.CommandNode<CommandSourceStack>> foreign =
                this.removeOwnNodes(commands, previous);
            this.registerCommand(commands, this.manager.commandTree().getNamedNode(label));
            this.restoreNodes(commands, foreign);
        });

        this.resendCommands();

        final @Nullable Map<String, ?> registered = this.registeredNodes.get(label);

        boolean ret = registered != null && !registered.isEmpty();
        if (!ret) {
            this.registeredCommands.remove(command);
        }
        return ret;
    }

    private void unregisterRoot(final Commands commands, final String label) {
        final @Nullable Map<String, com.mojang.brigadier.tree.CommandNode<CommandSourceStack>> removed =
            this.registeredNodes.remove(label);
        if (removed == null || removed.isEmpty()) {
            return;
        }
        this.registeredCommands.removeIf(command -> command.rootComponent().name().equals(label));

        this.modifyRegistered(commands, () -> this.removeOwnNodes(commands, removed));
    }

    /**
     * Removes registered nodes, except where another plugin or a server alias has taken over the label since.
     *
     * @param commands registrar
     * @param nodes    nodes registered by this manager, by label
     * @return nodes of others that now hold one of the labels
     */
    private Map<String, com.mojang.brigadier.tree.CommandNode<CommandSourceStack>> removeOwnNodes(
        final Commands commands,
        final Map<String, com.mojang.brigadier.tree.CommandNode<CommandSourceStack>> nodes
    ) {
        final RootCommandNode<CommandSourceStack> root = commands.getDispatcher().getRoot();
        final Map<String, com.mojang.brigadier.tree.CommandNode<CommandSourceStack>> foreign = new HashMap<>();
        nodes.forEach((label, node) -> {
            final com.mojang.brigadier.tree.@Nullable CommandNode<CommandSourceStack> current = root.getChild(label);
            if (current == node) {
                PaperInternals.removeCommand(root, label);
            } else if (current != null) {
                foreign.put(label, current);
            }
        });
        return foreign;
    }

    /**
     * Gives labels back to their owners after a registration, which always takes over the main label.
     *
     * @param commands registrar
     * @param nodes    nodes of others, by label
     */
    private void restoreNodes(
        final Commands commands,
        final Map<String, com.mojang.brigadier.tree.CommandNode<CommandSourceStack>> nodes
    ) {
        final RootCommandNode<CommandSourceStack> root = commands.getDispatcher().getRoot();
        nodes.forEach((label, node) -> {
            if (root.getChild(label) != node) {
                PaperInternals.removeCommand(root, label);
                root.addChild(node);
            }
        });
    }

    @Override
    public void unregisterRootCommand(final @NonNull CommandComponent<C> rootCommand) {
        final @Nullable Commands commands = this.commands;
        if (commands == null) {
            return;
        }

        this.unregisterRoot(commands, rootCommand.name());

        this.resendCommands();
    }

    private void resendCommands() {
        for (final Player player : this.metaHolder.owningPlugin().getServer().getOnlinePlayers()) {
            player.updateCommands();
        }
    }

    private void modifyRegistered(final Commands commands, final Runnable task) {
        try {
            PaperInternals.withValidRegistrar(commands, task);
        } catch (final LinkageError error) {
            throw new IllegalStateException(
                "This Paper version does not support changing commands after the COMMANDS lifecycle event",
                error
            );
        }
    }
}
