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
package gg.moonrise.engine.commands.bukkit.parser;

import gg.moonrise.engine.commands.bukkit.data.ProtoItemStack;
import gg.moonrise.engine.commands.bukkit.internal.ServerArgumentParser;
import io.papermc.paper.command.brigadier.argument.ArgumentTypes;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.incendo.cloud.component.CommandComponent;
import org.incendo.cloud.context.CommandContext;
import org.incendo.cloud.context.CommandInput;
import org.incendo.cloud.parser.ArgumentParseResult;
import org.incendo.cloud.parser.ArgumentParser;
import org.incendo.cloud.parser.ParserDescriptor;
import org.incendo.cloud.suggestion.SuggestionProvider;

/**
 * Parser for an item and its optional components into a {@link ProtoItemStack}, using Minecraft's item argument
 * for parsing and suggestions.
 *
 * @param <C> Command sender type
 */
public class ItemStackParser<C> implements ArgumentParser.FutureArgumentParser<C, ProtoItemStack> {

    /**
     * Creates a new item stack parser.
     *
     * @param <C> command sender type
     * @return the created parser
     */
    public static <C> @NonNull ParserDescriptor<C, ProtoItemStack> itemStackParser() {
        return ParserDescriptor.of(new ItemStackParser<>(), ProtoItemStack.class);
    }

    /**
     * Returns a {@link CommandComponent.Builder} using {@link #itemStackParser()} as the parser.
     *
     * @param <C> the command sender type
     * @return the component builder
     */
    public static <C> CommandComponent.@NonNull Builder<C, ProtoItemStack> itemStackComponent() {
        return CommandComponent.<C, ProtoItemStack>builder().parser(itemStackParser());
    }

    private final ArgumentParser<C, ProtoItemStack> parser;

    /**
     * Create a new {@link ItemStackParser}.
     */
    public ItemStackParser() {
        this.parser = new ServerArgumentParser<C, ItemStack>(ArgumentTypes::itemStack)
                .flatMapSuccess((ctx, item) -> ArgumentParseResult.successFuture(new ProtoItemStackImpl(item)));
    }

    @Override
    public final @NonNull CompletableFuture<@NonNull ArgumentParseResult<ProtoItemStack>> parseFuture(
            final @NonNull CommandContext<C> commandContext,
            final @NonNull CommandInput commandInput
    ) {
        return this.parser.parseFuture(commandContext, commandInput);
    }

    @Override
    public final @NonNull SuggestionProvider<C> suggestionProvider() {
        return this.parser.suggestionProvider();
    }


    private static final class ProtoItemStackImpl implements ProtoItemStack {

        private final ItemStack item;

        ProtoItemStackImpl(final @NonNull ItemStack item) {
            this.item = item;
        }

        @Override
        public @NonNull Material material() {
            return this.item.getType();
        }

        @Override
        public boolean hasExtraData() {
            return !this.item.isSimilar(ItemStack.of(this.item.getType()));
        }

        @Override
        public @NonNull ItemStack createItemStack(final int stackSize) throws IllegalArgumentException {
            if (stackSize > this.item.getMaxStackSize()) {
                throw new IllegalArgumentException(String.format(
                        "The maximum stack size for %s is %d",
                        this.item.getType(),
                        this.item.getMaxStackSize()
                ));
            }
            return this.item.asQuantity(stackSize);
        }
    }
}
