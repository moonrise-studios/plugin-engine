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
import gg.moonrise.engine.commands.bukkit.data.MultipleEntitySelector;
import io.papermc.paper.command.brigadier.argument.ArgumentTypes;
import io.papermc.paper.command.brigadier.argument.resolvers.selector.EntitySelectorArgumentResolver;
import java.util.Collection;
import java.util.List;
import org.bukkit.entity.Entity;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.incendo.cloud.component.CommandComponent;
import org.incendo.cloud.parser.ParserDescriptor;

/**
 * Parser for {@link MultipleEntitySelector}, using Minecraft's entity selector argument for parsing and suggestions.
 *
 * @param <C> sender type
 */
public final class MultipleEntitySelectorParser<C>
        extends SelectorParser<C, Entity, EntitySelectorArgumentResolver, MultipleEntitySelector> {

    /**
     * Creates a new multiple entity selector parser that allows empty results.
     *
     * @param <C> command sender type
     * @return the created parser
     */
    public static <C> @NonNull ParserDescriptor<C, MultipleEntitySelector> multipleEntitySelectorParser() {
        return multipleEntitySelectorParser(true /* allowEmpty */);
    }

    /**
     * Creates a new multiple entity selector parser.
     *
     * @param allowEmpty whether to allow empty selections
     * @param <C>        command sender type
     * @return the created parser
     */
    public static <C> @NonNull ParserDescriptor<C, MultipleEntitySelector> multipleEntitySelectorParser(final boolean allowEmpty) {
        return ParserDescriptor.of(new MultipleEntitySelectorParser<>(allowEmpty), MultipleEntitySelector.class);
    }

    /**
     * Returns a {@link CommandComponent.Builder} using {@link #multipleEntitySelectorParser()} as the parser.
     *
     * @param <C> the command sender type
     * @return the component builder
     */
    public static <C> CommandComponent.@NonNull Builder<C, MultipleEntitySelector> multipleEntitySelectorComponent() {
        return CommandComponent.<C, MultipleEntitySelector>builder().parser(multipleEntitySelectorParser());
    }

    private final boolean allowEmpty;

    /**
     * Creates a new {@link MultipleEntitySelectorParser}.
     *
     * @param allowEmpty Whether to allow an empty result
     */
    public MultipleEntitySelectorParser(final boolean allowEmpty) {
        super(ArgumentTypes::entities);
        this.allowEmpty = allowEmpty;
    }

    /**
     * Creates a new {@link MultipleEntitySelectorParser}.
     */
    public MultipleEntitySelectorParser() {
        this(true);
    }

    @Override
    MultipleEntitySelector mapResult(
            final @NonNull String input,
            final @NonNull List<Entity> selected
    ) throws CommandSyntaxException {
        if (selected.isEmpty() && !this.allowEmpty) {
            throw notFound("argument.entity.notfound.entity");
        }
        return new MultipleEntitySelector() {
            @Override
            public @NonNull String inputString() {
                return input;
            }

            @Override
            public @NonNull Collection<Entity> values() {
                return selected;
            }
        };
    }
}
