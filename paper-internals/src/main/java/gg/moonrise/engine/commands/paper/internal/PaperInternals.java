package gg.moonrise.engine.commands.paper.internal;

import com.mojang.brigadier.tree.CommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.command.brigadier.PaperCommands;

/**
 * Access to the Paper server internals that have no API replacement.
 *
 * <p>Callers must handle {@link LinkageError}, which is thrown when a Paper version renames or removes one of these
 * internals, so that a change costs one feature and not the whole command manager.</p>
 */
public final class PaperInternals {

    private PaperInternals() {
    }

    /**
     * Sets whether a command source may use entity selectors without the {@code minecraft.command.selector}
     * permission. Sources that were not created by the server are left alone.
     *
     * @param source command source
     * @param bypass whether to skip the permission check
     * @return the previous value
     */
    public static boolean bypassSelectorPermission(CommandSourceStack source, boolean bypass) {
        if (!(source instanceof net.minecraft.commands.CommandSourceStack stack)) {
            return false;
        }
        boolean previous = stack.bypassSelectorPermissions;
        stack.bypassSelectorPermissions = bypass;
        return previous;
    }

    /**
     * Runs a task that uses the command registrar, which Paper otherwise rejects outside the {@code COMMANDS}
     * lifecycle event.
     *
     * @param commands registrar passed to the lifecycle event
     * @param task     task to run
     */
    public static void withValidRegistrar(Commands commands, Runnable task) {
        PaperCommands paperCommands = (PaperCommands) commands;
        boolean valid = isValid(paperCommands);
        paperCommands.setValid();
        try {
            task.run();
        } finally {
            if (!valid) {
                paperCommands.invalidate();
            }
        }
    }

    /**
     * Removes a child from a command node.
     *
     * @param node parent node
     * @param name child name
     */
    public static void removeCommand(CommandNode<CommandSourceStack> node, String name) {
        node.removeCommand(name);
    }

    private static boolean isValid(PaperCommands commands) {
        try {
            commands.getDispatcher();
            return true;
        } catch (IllegalStateException invalid) {
            return false;
        }
    }
}
