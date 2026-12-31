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

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import gg.moonrise.engine.commands.bukkit.BukkitCommandContextKeys;
import gg.moonrise.engine.commands.bukkit.internal.ServerArgumentParser;
import gg.moonrise.engine.commands.paper.internal.PaperInternals;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.MessageComponentSerializer;
import io.papermc.paper.command.brigadier.argument.resolvers.selector.SelectorArgumentResolver;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Entity;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.checkerframework.framework.qual.DefaultQualifier;
import org.incendo.cloud.brigadier.parser.WrappedBrigadierParser;
import org.incendo.cloud.context.CommandContext;
import org.incendo.cloud.context.CommandInput;
import org.incendo.cloud.parser.ArgumentParseResult;
import org.incendo.cloud.parser.ArgumentParser;
import org.incendo.cloud.suggestion.Suggestion;
import org.incendo.cloud.suggestion.SuggestionProvider;

/**
 * Shared behaviour of the entity selector parsers.
 *
 * <p>Selectors are resolved on the sender's scheduler. Resolving them does not need the
 * {@code minecraft.command.selector} permission, as in Cloud. The server still checks it when it parses a typed
 * command, before this parser runs. Since Paper 26.4, parsing and suggesting here check it as well.</p>
 *
 * @param <C> command sender type
 * @param <E> selected entity type
 * @param <R> Paper resolver type
 * @param <T> parser output type
 */
@DefaultQualifier(NonNull.class)
abstract class SelectorParser<C, E extends Entity, R extends SelectorArgumentResolver<List<E>>, T>
        implements ArgumentParser.FutureArgumentParser<C, T>, SuggestionProvider<C> {

    private static final AtomicBoolean WARNED = new AtomicBoolean();

    private final ServerArgumentParser<C, R> parser;

    SelectorParser(final Supplier<ArgumentType<R>> argumentType) {
        this.parser = new ServerArgumentParser<>(argumentType);
    }

    /**
     * Creates the parser output.
     *
     * @param input    selector as typed by the sender
     * @param selected selected entities
     * @return output
     * @throws CommandSyntaxException if the selection is not acceptable
     */
    abstract T mapResult(String input, List<E> selected) throws CommandSyntaxException;

    @Override
    public final CompletableFuture<ArgumentParseResult<T>> parseFuture(
            final CommandContext<C> commandContext,
            final CommandInput commandInput
    ) {
        return CompletableFuture.supplyAsync(() -> {
            final CommandInput originalInput = commandInput.copy();
            final ArgumentParseResult<R> result = this.parser.parse(commandContext, commandInput);
            if (result.failure().isPresent()) {
                return ArgumentParseResult.failure(result.failure().get());
            }
            final R resolver = result.parsedValue().orElseThrow();
            final CommandSourceStack source = source(commandContext);
            try {
                // Paper returns lazy views, which must not leave the sender's thread.
                final List<E> selected = withSelectorPermission(source, () -> List.copyOf(resolver.resolve(source)));
                return ArgumentParseResult.success(this.mapResult(originalInput.difference(commandInput), selected));
            } catch (final CommandSyntaxException ex) {
                return ArgumentParseResult.failure(ex);
            }
        }, commandContext.get(BukkitCommandContextKeys.SENDER_SCHEDULER_EXECUTOR));
    }

    @Override
    public final CompletableFuture<? extends @NonNull Iterable<? extends @NonNull Suggestion>> suggestionsFuture(
            final CommandContext<C> commandContext,
            final CommandInput input
    ) {
        try {
            // The permission is only granted during this call, so the suggestions must be computed before it returns.
            return CompletableFuture.completedFuture(withSelectorPermission(
                    source(commandContext),
                    () -> this.parser.suggestionsFuture(commandContext, input).join()
            ));
        } catch (final CommandSyntaxException ex) {
            return CompletableFuture.failedFuture(ex);
        }
    }

    static CommandSyntaxException notFound(final String translationKey) {
        return new SimpleCommandExceptionType(
                MessageComponentSerializer.message().serialize(Component.translatable(translationKey))
        ).create();
    }

    private static CommandSourceStack source(final CommandContext<?> commandContext) {
        return commandContext.get(WrappedBrigadierParser.COMMAND_CONTEXT_BRIGADIER_NATIVE_SENDER);
    }

    private static <V> V withSelectorPermission(
            final CommandSourceStack source,
            final Callable<V> task
    ) throws CommandSyntaxException {
        final boolean previous = bypassSelectorPermission(source, true);
        try {
            return task.call();
        } catch (final CommandSyntaxException | RuntimeException ex) {
            throw ex;
        } catch (final Exception ex) {
            throw new CompletionException(ex);
        } finally {
            bypassSelectorPermission(source, previous);
        }
    }

    private static boolean bypassSelectorPermission(final CommandSourceStack source, final boolean bypass) {
        try {
            return PaperInternals.bypassSelectorPermission(source, bypass);
        } catch (final LinkageError error) {
            if (WARNED.compareAndSet(false, true)) {
                Logger.getLogger(SelectorParser.class.getName()).log(
                        Level.WARNING,
                        "This Paper version changed its selector permission check. Selectors such as @a"
                                + " now need minecraft.command.selector in flags and commands run from code too.",
                        error
                );
            }
            return false;
        }
    }
}
