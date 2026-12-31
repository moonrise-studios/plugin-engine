package gg.moonrise.engine.commands.paper;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarFile;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Keeps the command manager a near drop-in replacement: every public member of the Cloud Paper artifacts must exist
 * here under the renamed package, except for what is deliberately left out.
 */
class DropInCompatibilityTest {

    /** Spigot, Commodore and pre-Brigadier support, plus Cloud's own internals. */
    private static final List<String> LEFT_OUT = List.of(
            "org.incendo.cloud.bukkit.internal.",
            "org.incendo.cloud.bukkit.BukkitCommand",
            "org.incendo.cloud.bukkit.BukkitPluginRegistrationHandler",
            "org.incendo.cloud.bukkit.parser.selector.SelectorUnsupportedException",
            "org.incendo.cloud.paper.LegacyPaperCommandManager",
            "org.incendo.cloud.paper.suggestion."
    );
    private static final Set<String> KEPT_DESPITE_PREFIX = Set.of(
            "org.incendo.cloud.bukkit.BukkitCommandContextKeys",
            "org.incendo.cloud.bukkit.BukkitCommandMeta"
    );
    /** Marked internal in Cloud. */
    private static final Set<String> INTERNAL_METHODS = Set.of("mapResult", "fromPluginHolder", "legacyParse", "legacySuggestions");

    @Test
    void everyPublicMemberOfCloudPaperExists() throws Exception {
        Set<String> missing = new TreeSet<>();
        int checked = 0;
        for (String artifact : List.of("org.incendo.cloud.paper.PaperCommandManager", "org.incendo.cloud.bukkit.BukkitParsers")) {
            for (Class<?> upstream : publicClasses(artifact)) {
                checked++;
                Class<?> ours;
                try {
                    ours = load(renamed(upstream.getName()));
                } catch (ClassNotFoundException e) {
                    missing.add(upstream.getName());
                    continue;
                }
                Set<String> available = members(ours, true).collect(Collectors.toSet());
                members(upstream, false)
                        .map(DropInCompatibilityTest::renamed)
                        .filter(member -> !available.contains(member))
                        .forEach(member -> missing.add(upstream.getName() + ": " + member));
            }
        }

        assertTrue(checked > 40, "only found " + checked + " classes to compare");
        assertEquals(Set.of(), missing);
    }

    private static List<Class<?>> publicClasses(String classInJar) throws Exception {
        Path jar = Path.of(load(classInJar).getProtectionDomain().getCodeSource().getLocation().toURI());
        List<Class<?>> classes = new ArrayList<>();
        try (JarFile file = new JarFile(jar.toFile())) {
            for (String entry : file.stream().map(Object::toString).filter(name -> name.endsWith(".class")).toList()) {
                String name = entry.substring(0, entry.length() - ".class".length()).replace('/', '.');
                boolean leftOut = !KEPT_DESPITE_PREFIX.contains(name) && LEFT_OUT.stream().anyMatch(name::startsWith);
                if (leftOut || name.endsWith("-info")) {
                    continue;
                }
                Class<?> type = load(name);
                if (isVisible(type)) {
                    classes.add(type);
                }
            }
        }
        return classes;
    }

    private static boolean isVisible(Class<?> type) {
        return Modifier.isPublic(type.getModifiers()) && !type.isSynthetic()
                && (type.getDeclaringClass() == null || isVisible(type.getDeclaringClass()));
    }

    private static Stream<String> members(Class<?> type, boolean inherited) {
        Stream<Method> methods = Arrays.stream(inherited ? type.getMethods() : type.getDeclaredMethods())
                .filter(method -> !method.isSynthetic() && !INTERNAL_METHODS.contains(method.getName()));
        return Stream.of(
                        methods.map(method -> visible(method, method.getName(), method.getReturnType())),
                        Arrays.stream(type.getConstructors()).map((Constructor<?> constructor) -> visible(constructor, "<init>", type)),
                        Arrays.stream(type.getFields()).map((Field field) -> field.getName() + " " + field.getType().getName())
                )
                .flatMap(stream -> stream)
                .filter(member -> !member.isEmpty());
    }

    private static String visible(Executable member, String name, Class<?> returnType) {
        if (!Modifier.isPublic(member.getModifiers())) {
            return "";
        }
        return Arrays.stream(member.getParameterTypes()).map(Class::getName)
                .collect(Collectors.joining(",", name + "(", ") " + returnType.getName()));
    }

    private static String renamed(String text) {
        return text
                .replaceAll("org\\.incendo\\.cloud\\.(bukkit|paper)\\b", "gg.moonrise.engine.commands.$1")
                .replace("CloudBukkitCapabilities", "BukkitCapabilities");
    }

    private static Class<?> load(String name) throws ClassNotFoundException {
        return Class.forName(name, false, DropInCompatibilityTest.class.getClassLoader());
    }
}
