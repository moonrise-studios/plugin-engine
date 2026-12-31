package io.papermc.paper.command.brigadier;

import net.minecraft.commands.suggestions.SuggestionContext;
import org.bukkit.command.CommandSender;

/** Declared from Paper 26.4, which introduced it. Never packaged. */
public class CommandSourceStackSuggestionContext {

    public static SuggestionContext from(CommandSender sender, net.minecraft.commands.CommandSourceStack source) {
        throw new AssertionError("stub");
    }
}
