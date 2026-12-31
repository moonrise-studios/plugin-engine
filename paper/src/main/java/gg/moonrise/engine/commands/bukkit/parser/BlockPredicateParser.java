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

import gg.moonrise.engine.commands.bukkit.data.BlockPredicate;
import gg.moonrise.engine.commands.bukkit.internal.ServerArgumentParser;
import io.papermc.paper.command.brigadier.argument.ArgumentTypes;
import io.papermc.paper.command.brigadier.argument.predicate.BlockInWorldPredicate;
import java.util.concurrent.CompletableFuture;
import org.bukkit.block.Block;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.incendo.cloud.component.CommandComponent;
import org.incendo.cloud.context.CommandContext;
import org.incendo.cloud.context.CommandInput;
import org.incendo.cloud.parser.ArgumentParseResult;
import org.incendo.cloud.parser.ArgumentParser;
import org.incendo.cloud.parser.ParserDescriptor;
import org.incendo.cloud.suggestion.SuggestionProvider;

/**
 * Parser for {@link BlockPredicate}.
 *
 * <p>Uses Minecraft's block predicate argument for parsing and suggestions.</p>
 *
 * @param <C> Command sender type
 */
public final class BlockPredicateParser<C> implements ArgumentParser.FutureArgumentParser<C, BlockPredicate> {

    /**
     * Creates a block predicate parser.
     *
     * @param <C> command sender type
     * @return the created parser
     */
    public static <C> @NonNull ParserDescriptor<C, BlockPredicate> blockPredicateParser() {
        return ParserDescriptor.of(new BlockPredicateParser<>(), BlockPredicate.class);
    }

    /**
     * Returns a {@link CommandComponent.Builder} using {@link #blockPredicateParser()} as the parser.
     *
     * @param <C> the command sender type
     * @return the component builder
     */
    public static <C> CommandComponent.@NonNull Builder<C, BlockPredicate> blockPredicateComponent() {
        return CommandComponent.<C, BlockPredicate>builder().parser(blockPredicateParser());
    }

    private final ArgumentParser<C, BlockPredicate> parser;

    /**
     * Create a new {@link BlockPredicateParser}.
     *
     */
    public BlockPredicateParser() {
        this.parser = new ServerArgumentParser<C, BlockInWorldPredicate>(ArgumentTypes::blockInWorldPredicate)
                .flatMapSuccess((ctx, predicate) -> ArgumentParseResult.successFuture(new BlockPredicateImpl(predicate, false)));
    }

    @Override
    public @NonNull CompletableFuture<ArgumentParseResult<@NonNull BlockPredicate>> parseFuture(
            final @NonNull CommandContext<@NonNull C> commandContext,
            final @NonNull CommandInput commandInput
    ) {
        return this.parser.parseFuture(commandContext, commandInput);
    }

    @Override
    public @NonNull SuggestionProvider<C> suggestionProvider() {
        return this.parser.suggestionProvider();
    }


    private static final class BlockPredicateImpl implements BlockPredicate {

        private final BlockInWorldPredicate predicate;
        private final boolean loadChunks;

        BlockPredicateImpl(final @NonNull BlockInWorldPredicate predicate, final boolean loadChunks) {
            this.predicate = predicate;
            this.loadChunks = loadChunks;
        }

        @Override
        public boolean test(final @NonNull Block block) {
            return this.predicate.testBlock(block, this.loadChunks) == BlockInWorldPredicate.Result.TRUE;
        }

        @Override
        public @NonNull BlockPredicate loadChunks() {
            return this.loadChunks ? this : new BlockPredicateImpl(this.predicate, true);
        }
    }
}
