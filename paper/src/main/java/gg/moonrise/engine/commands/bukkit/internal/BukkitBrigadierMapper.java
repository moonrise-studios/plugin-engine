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
package gg.moonrise.engine.commands.bukkit.internal;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import gg.moonrise.engine.commands.bukkit.parser.BlockPredicateParser;
import gg.moonrise.engine.commands.bukkit.parser.EnchantmentParser;
import gg.moonrise.engine.commands.bukkit.parser.ItemStackParser;
import gg.moonrise.engine.commands.bukkit.parser.ItemStackPredicateParser;
import gg.moonrise.engine.commands.bukkit.parser.NamespacedKeyParser;
import gg.moonrise.engine.commands.bukkit.parser.location.Location2DParser;
import gg.moonrise.engine.commands.bukkit.parser.location.LocationParser;
import gg.moonrise.engine.commands.bukkit.parser.selector.MultipleEntitySelectorParser;
import gg.moonrise.engine.commands.bukkit.parser.selector.MultiplePlayerSelectorParser;
import gg.moonrise.engine.commands.bukkit.parser.selector.SingleEntitySelectorParser;
import gg.moonrise.engine.commands.bukkit.parser.selector.SinglePlayerSelectorParser;
import gg.moonrise.engine.commands.paper.parser.KeyedWorldParser;
import io.leangen.geantyref.TypeToken;
import io.papermc.paper.command.brigadier.argument.ArgumentTypes;
import io.papermc.paper.registry.RegistryKey;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.incendo.cloud.brigadier.CloudBrigadierManager;
import org.incendo.cloud.parser.ArgumentParser;
import org.incendo.cloud.parser.standard.UUIDParser;

/**
 * Maps parsers to the Minecraft argument types exposed by {@link ArgumentTypes}, for client side validation and
 * suggestions.
 *
 * @param <C> command sender type
 */
public final class BukkitBrigadierMapper<C> {

    private final Logger logger;
    private final CloudBrigadierManager<C, ?> brigadierManager;

    /**
     * Creates a new mapper.
     *
     * @param logger           logger for errors
     * @param brigadierManager The {@link CloudBrigadierManager} to use for mapping
     */
    public BukkitBrigadierMapper(
        final @NonNull Logger logger,
        final @NonNull CloudBrigadierManager<C, ?> brigadierManager
    ) {
        this.logger = logger;
        this.brigadierManager = brigadierManager;
    }

    /**
     * Register Brigadier mappings for the built-in parsers.
     */
    public void registerBuiltInMappings() {
        this.map(new TypeToken<UUIDParser<C>>() {}, ArgumentTypes::uuid, false);
        this.map(new TypeToken<NamespacedKeyParser<C>>() {}, ArgumentTypes::namespacedKey, true);
        this.map(new TypeToken<KeyedWorldParser<C>>() {}, ArgumentTypes::namespacedKey, true);
        this.map(new TypeToken<EnchantmentParser<C>>() {}, () -> ArgumentTypes.resourceKey(RegistryKey.ENCHANTMENT), false);
        this.map(new TypeToken<ItemStackParser<C>>() {}, ArgumentTypes::itemStack, false);
        this.map(new TypeToken<ItemStackPredicateParser<C>>() {}, ArgumentTypes::itemPredicate, false);
        this.map(new TypeToken<BlockPredicateParser<C>>() {}, ArgumentTypes::blockInWorldPredicate, false);
        this.map(new TypeToken<SingleEntitySelectorParser<C>>() {}, ArgumentTypes::entity, false);
        this.map(new TypeToken<SinglePlayerSelectorParser<C>>() {}, ArgumentTypes::player, false);
        this.map(new TypeToken<MultipleEntitySelectorParser<C>>() {}, ArgumentTypes::entities, false);
        this.map(new TypeToken<MultiplePlayerSelectorParser<C>>() {}, ArgumentTypes::players, false);
        this.map(new TypeToken<LocationParser<C>>() {}, () -> ArgumentTypes.finePosition(true), false);
        this.map(new TypeToken<Location2DParser<C>>() {}, () -> ArgumentTypes.columnFinePosition(true), false);
    }

    /**
     * Maps a parser to a Minecraft argument type.
     *
     * @param parserType       parser type
     * @param argumentType     supplier of the argument type, called once the server can create argument types
     * @param cloudSuggestions whether to use the suggestions of the parser instead of those of the argument type
     * @param <T>              parser type
     */
    public <T extends ArgumentParser<C, ?>> void map(
        final @NonNull TypeToken<T> parserType,
        final @NonNull Supplier<ArgumentType<?>> argumentType,
        final boolean cloudSuggestions
    ) {
        this.brigadierManager.registerMapping(parserType, builder -> {
            builder.to(parser -> {
                try {
                    return argumentType.get();
                } catch (final RuntimeException | LinkageError e) {
                    this.logger.log(
                        Level.WARNING,
                        "Failed to create the argument type for " + parserType.getType()
                            + ", falling back to StringArgumentType.word()",
                        e
                    );
                    return StringArgumentType.word();
                }
            });
            if (cloudSuggestions) {
                builder.cloudSuggestions();
            }
        });
    }
}
