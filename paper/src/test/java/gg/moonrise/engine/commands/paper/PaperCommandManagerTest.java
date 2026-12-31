package gg.moonrise.engine.commands.paper;

import gg.moonrise.engine.commands.bukkit.BukkitCapabilities;
import gg.moonrise.engine.commands.bukkit.annotation.specifier.DefaultNamespace;
import gg.moonrise.engine.paper.support.MockBukkitTest;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.incendo.cloud.annotations.AnnotationParser;
import org.incendo.cloud.annotations.Argument;
import org.incendo.cloud.annotations.Command;
import org.incendo.cloud.annotations.Permission;
import org.incendo.cloud.exception.NoPermissionException;
import org.incendo.cloud.execution.ExecutionCoordinator;
import org.incendo.cloud.suggestion.Suggestion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.plugin.PluginMock;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaperCommandManagerTest extends MockBukkitTest {

    private final List<Object> received = new ArrayList<>();
    private PaperCommandManager<CommandSourceStack> manager;
    private PlayerMock player;

    @BeforeEach
    void registerAnnotatedCommands() {
        server.addSimpleWorld("world");
        player = server.addPlayer("Steve");
        PluginMock.builder().withPluginName("Example").withOnEnable(plugin -> {
            manager = PaperCommandManager.builder()
                    .executionCoordinator(ExecutionCoordinator.simpleCoordinator())
                    .buildOnEnable(plugin);
        }).build();
        new AnnotationParser<>(manager, CommandSourceStack.class).parse(new Commands());
    }

    @Test
    void parsesPaperTypesForAnnotatedMethods() {
        execute("test player Steve");
        execute("test world minecraft:world");
        execute("test material stone");
        execute("test key value");

        assertEquals(List.of(player, server.getWorld("world"), Material.STONE, new NamespacedKey("example", "value")), received);
    }

    @Test
    void suggestsOnlinePlayers() {
        List<String> suggestions = manager.suggestionFactory().suggestImmediately(source(player), "test player ")
                .list().stream().map(Suggestion::suggestion).toList();

        assertEquals(List.of("Steve"), suggestions);
    }

    @Test
    void checksPermissionsOfTheSender() {
        CompletionException failure = assertThrows(CompletionException.class, () -> execute("test secret"));
        assertInstanceOf(NoPermissionException.class, failure.getCause());

        player.addAttachment(MockBukkit.createMockPlugin("Permissions"), "test.secret", true);
        execute("test secret");
        assertEquals(List.of("secret"), received);
    }

    @Test
    void reportsPaperCapabilities() {
        assertTrue(manager.hasCapability(BukkitCapabilities.NATIVE_BRIGADIER));
        assertFalse(manager.hasCapability(BukkitCapabilities.COMMODORE_BRIGADIER));
        assertTrue(manager.hasBrigadierManager());
    }

    private void execute(String input) {
        manager.commandExecutor().executeCommand(source(player), input).join();
    }

    private static CommandSourceStack source(Player player) {
        return new CommandSourceStack() {
            @Override
            public Location getLocation() {
                return player.getLocation();
            }

            @Override
            public CommandSender getSender() {
                return player;
            }

            @Override
            public Entity getExecutor() {
                return player;
            }

            @Override
            public CommandSourceStack withLocation(Location location) {
                throw new UnsupportedOperationException();
            }

            @Override
            public CommandSourceStack withExecutor(Entity executor) {
                throw new UnsupportedOperationException();
            }
        };
    }

    @SuppressWarnings("unused")
    private final class Commands {

        @Command("test player <value>")
        public void player(CommandSourceStack source, @Argument("value") Player value) {
            received.add(value);
        }

        @Command("test world <value>")
        public void world(CommandSourceStack source, @Argument("value") World value) {
            received.add(value);
        }

        @Command("test material <value>")
        public void material(CommandSourceStack source, @Argument("value") Material value) {
            received.add(value);
        }

        @Command("test key <value>")
        public void key(CommandSourceStack source, @Argument("value") @DefaultNamespace("example") NamespacedKey value) {
            received.add(value);
        }

        @Command("test secret")
        @Permission("test.secret")
        public void secret(CommandSourceStack source) {
            received.add("secret");
        }
    }
}
