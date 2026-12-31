package gg.moonrise.engine.commands.bukkit.internal;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import gg.moonrise.engine.commands.paper.internal.PaperInternals;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.incendo.cloud.brigadier.parser.WrappedBrigadierParser;
import org.incendo.cloud.context.CommandContext;
import org.incendo.cloud.context.CommandInput;
import org.incendo.cloud.parser.ArgumentParseResult;
import org.incendo.cloud.parser.ArgumentParser;
import org.incendo.cloud.suggestion.Suggestion;
import org.incendo.cloud.suggestion.SuggestionProvider;

/**
 * Parses with an argument type of the server.
 *
 * <p>Since Paper 26.4 these types need a context that the server only provides while it parses a command itself.
 * {@link WrappedBrigadierParser} runs afterwards and does not pass one, so this parser adds it.</p>
 *
 * @param <C> command sender type
 * @param <T> parser output type
 */
public final class ServerArgumentParser<C, T> implements ArgumentParser<C, T>, SuggestionProvider<C> {

    private static final ContextFactory PARSE_CONTEXT = new ContextFactory(PaperInternals::parseContext);
    private static final ContextFactory SUGGESTION_CONTEXT = new ContextFactory(PaperInternals::suggestionContext);

    private final Supplier<ArgumentType<T>> argumentType;

    /**
     * Creates a new parser.
     *
     * @param argumentType supplies the argument type, once the server can create it
     */
    public ServerArgumentParser(final @NonNull Supplier<ArgumentType<T>> argumentType) {
        this.argumentType = argumentType;
    }

    @Override
    public @NonNull ArgumentParseResult<@NonNull T> parse(
            final @NonNull CommandContext<@NonNull C> commandContext,
            final @NonNull CommandInput commandInput
    ) {
        final @Nullable Object source = PARSE_CONTEXT.create(commandContext);
        final WrappedBrigadierParser<C, T> parser = source == null
                ? new WrappedBrigadierParser<>(this.argumentType)
                : new WrappedBrigadierParser<>(this.argumentType, (type, reader) -> type.parse(reader, source));
        return parser.parse(commandContext, commandInput);
    }

    @Override
    public @NonNull CompletableFuture<? extends @NonNull Iterable<? extends @NonNull Suggestion>> suggestionsFuture(
            final @NonNull CommandContext<C> commandContext,
            final @NonNull CommandInput input
    ) {
        final @Nullable Object source = SUGGESTION_CONTEXT.create(commandContext);
        final WrappedBrigadierParser<C, T> parser = source == null
                ? new WrappedBrigadierParser<>(this.argumentType)
                : new WrappedBrigadierParser<>(new SourceReplacingType<>(this.argumentType.get(), source));
        return parser.suggestionsFuture(commandContext, input);
    }

    private record SourceReplacingType<T>(ArgumentType<T> type, Object source) implements ArgumentType<T> {

        @Override
        public T parse(final StringReader reader) throws CommandSyntaxException {
            return this.type.parse(reader);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <S> CompletableFuture<Suggestions> listSuggestions(
                final com.mojang.brigadier.context.CommandContext<S> context,
                final SuggestionsBuilder builder
        ) {
            return this.type.listSuggestions(
                    ((com.mojang.brigadier.context.CommandContext<Object>) context).copyFor(this.source),
                    builder
            );
        }

        @Override
        public Collection<String> getExamples() {
            return this.type.getExamples();
        }
    }

    private static final class ContextFactory {

        private final Function<CommandSourceStack, Object> factory;
        private volatile boolean supported = true;

        ContextFactory(final Function<CommandSourceStack, Object> factory) {
            this.factory = factory;
        }

        /**
         * Creates the context for the sender of a command.
         *
         * @param commandContext command context
         * @return the context, or {@code null} if this Paper version does not use one
         */
        @Nullable Object create(final CommandContext<?> commandContext) {
            final @Nullable Object source = commandContext.getOrDefault(
                    WrappedBrigadierParser.COMMAND_CONTEXT_BRIGADIER_NATIVE_SENDER,
                    null
            );
            if (!this.supported || !(source instanceof CommandSourceStack stack)) {
                return null;
            }
            try {
                return this.factory.apply(stack);
            } catch (final LinkageError error) {
                this.supported = false;
                return null;
            }
        }
    }
}
