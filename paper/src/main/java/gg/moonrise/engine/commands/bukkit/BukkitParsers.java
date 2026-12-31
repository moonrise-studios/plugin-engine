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
package gg.moonrise.engine.commands.bukkit;

import gg.moonrise.engine.commands.bukkit.annotation.specifier.AllowEmptySelection;
import gg.moonrise.engine.commands.bukkit.annotation.specifier.DefaultNamespace;
import gg.moonrise.engine.commands.bukkit.annotation.specifier.RequireExplicitNamespace;
import gg.moonrise.engine.commands.bukkit.data.MultipleEntitySelector;
import gg.moonrise.engine.commands.bukkit.data.MultiplePlayerSelector;
import gg.moonrise.engine.commands.bukkit.parser.BlockPredicateParser;
import gg.moonrise.engine.commands.bukkit.parser.EnchantmentParser;
import gg.moonrise.engine.commands.bukkit.parser.ItemStackParser;
import gg.moonrise.engine.commands.bukkit.parser.ItemStackPredicateParser;
import gg.moonrise.engine.commands.bukkit.parser.MaterialParser;
import gg.moonrise.engine.commands.bukkit.parser.NamespacedKeyParser;
import gg.moonrise.engine.commands.bukkit.parser.OfflinePlayerParser;
import gg.moonrise.engine.commands.bukkit.parser.PlayerParser;
import gg.moonrise.engine.commands.bukkit.parser.WorldParser;
import gg.moonrise.engine.commands.bukkit.parser.location.Location2DParser;
import gg.moonrise.engine.commands.bukkit.parser.location.LocationParser;
import gg.moonrise.engine.commands.bukkit.parser.selector.MultipleEntitySelectorParser;
import gg.moonrise.engine.commands.bukkit.parser.selector.MultiplePlayerSelectorParser;
import gg.moonrise.engine.commands.bukkit.parser.selector.SingleEntitySelectorParser;
import gg.moonrise.engine.commands.bukkit.parser.selector.SinglePlayerSelectorParser;
import io.leangen.geantyref.TypeToken;
import org.bukkit.NamespacedKey;
import org.incendo.cloud.CommandManager;
import org.incendo.cloud.parser.ParserParameters;

public final class BukkitParsers {
    private BukkitParsers() {
    }

    /**
     * Register the Bukkit parsers.
     *
     * @param manager manager
     * @param <C>     sender type
     */
    public static <C> void register(final CommandManager<C> manager) {
        /* Register Bukkit Parsers */
        manager.parserRegistry()
            .registerParser(WorldParser.worldParser())
            .registerParser(MaterialParser.materialParser())
            .registerParser(PlayerParser.playerParser())
            .registerParser(OfflinePlayerParser.offlinePlayerParser())
            .registerParser(EnchantmentParser.enchantmentParser())
            .registerParser(LocationParser.locationParser())
            .registerParser(Location2DParser.location2DParser())
            .registerParser(ItemStackParser.itemStackParser())
            .registerParser(SingleEntitySelectorParser.singleEntitySelectorParser())
            .registerParser(SinglePlayerSelectorParser.singlePlayerSelectorParser());

        /* Register Entity Selector Parsers */
        manager.parserRegistry().registerAnnotationMapper(
            AllowEmptySelection.class,
            (annotation, type) -> ParserParameters.single(
                BukkitParserParameters.ALLOW_EMPTY_SELECTOR_RESULT,
                annotation.value()
            )
        );
        manager.parserRegistry().registerParserSupplier(
            TypeToken.get(MultipleEntitySelector.class),
            parserParameters -> new MultipleEntitySelectorParser<>(
                parserParameters.get(BukkitParserParameters.ALLOW_EMPTY_SELECTOR_RESULT, true)
            )
        );
        manager.parserRegistry().registerParserSupplier(
            TypeToken.get(MultiplePlayerSelector.class),
            parserParameters -> new MultiplePlayerSelectorParser<>(
                parserParameters.get(BukkitParserParameters.ALLOW_EMPTY_SELECTOR_RESULT, true)
            )
        );

        manager.parserRegistry().registerParserSupplier(
            TypeToken.get(NamespacedKey.class),
            parserParameters -> new NamespacedKeyParser<>(
                parserParameters.has(BukkitParserParameters.REQUIRE_EXPLICIT_NAMESPACE),
                parserParameters.get(BukkitParserParameters.DEFAULT_NAMESPACE, NamespacedKey.MINECRAFT)
            )
        );
        manager.parserRegistry().registerAnnotationMapper(
            RequireExplicitNamespace.class,
            (annotation, type) -> ParserParameters.single(BukkitParserParameters.REQUIRE_EXPLICIT_NAMESPACE, true)
        );
        manager.parserRegistry().registerAnnotationMapper(
            DefaultNamespace.class,
            (annotation, type) -> ParserParameters.single(BukkitParserParameters.DEFAULT_NAMESPACE, annotation.value())
        );

        manager.parserRegistry()
            .registerParser(ItemStackPredicateParser.itemStackPredicateParser())
            .registerParser(BlockPredicateParser.blockPredicateParser());
    }
}
