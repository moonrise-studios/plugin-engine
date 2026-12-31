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
package gg.moonrise.engine.commands.bukkit.parser.selector;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import gg.moonrise.engine.commands.bukkit.data.MultiplePlayerSelector;
import io.papermc.paper.command.brigadier.argument.ArgumentTypes;
import io.papermc.paper.command.brigadier.argument.resolvers.selector.PlayerSelectorArgumentResolver;
import java.util.Collection;
import java.util.List;
import org.bukkit.entity.Player;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.incendo.cloud.component.CommandComponent;
import org.incendo.cloud.parser.ParserDescriptor;

/**
 * Parser for {@link MultiplePlayerSelector}, using Minecraft's entity selector argument for parsing and suggestions.
 *
 * @param <C> sender type
 */
public final class MultiplePlayerSelectorParser<C>
        extends SelectorParser<C, Player, PlayerSelectorArgumentResolver, MultiplePlayerSelector> {

    /**
     * Creates a new multiple player selector parser that allows empty results.
     *
     * @param <C> command sender type
     * @return the created parser
     */
    public static <C> @NonNull ParserDescriptor<C, MultiplePlayerSelector> multiplePlayerSelectorParser() {
        return multiplePlayerSelectorParser(true /* allowEmpty */);
    }

    /**
     * Creates a new multiple player selector parser.
     *
     * @param allowEmpty whether to allow empty selections
     * @param <C>        command sender type
     * @return the created parser
     */
    public static <C> @NonNull ParserDescriptor<C, MultiplePlayerSelector> multiplePlayerSelectorParser(final boolean allowEmpty) {
        return ParserDescriptor.of(new MultiplePlayerSelectorParser<>(allowEmpty), MultiplePlayerSelector.class);
    }

    /**
     * Returns a {@link CommandComponent.Builder} using {@link #multiplePlayerSelectorParser()} as the parser.
     *
     * @param <C> the command sender type
     * @return the component builder
     */
    public static <C> CommandComponent.@NonNull Builder<C, MultiplePlayerSelector> multiplePlayerSelectorComponent() {
        return CommandComponent.<C, MultiplePlayerSelector>builder().parser(multiplePlayerSelectorParser());
    }

    private final boolean allowEmpty;

    /**
     * Creates a new {@link MultiplePlayerSelectorParser}.
     *
     * @param allowEmpty Whether to allow an empty result
     */
    public MultiplePlayerSelectorParser(final boolean allowEmpty) {
        super(ArgumentTypes::players);
        this.allowEmpty = allowEmpty;
    }

    /**
     * Creates a new {@link MultiplePlayerSelectorParser}.
     */
    public MultiplePlayerSelectorParser() {
        this(true);
    }

    @Override
    MultiplePlayerSelector mapResult(
            final @NonNull String input,
            final @NonNull List<Player> selected
    ) throws CommandSyntaxException {
        if (selected.isEmpty() && !this.allowEmpty) {
            throw notFound("argument.entity.notfound.player");
        }
        return new MultiplePlayerSelector() {
            @Override
            public @NonNull String inputString() {
                return input;
            }

            @Override
            public @NonNull Collection<Player> values() {
                return selected;
            }
        };
    }
}
