import io.papermc.paperweight.userdev.ReobfArtifactConfiguration

plugins {
    id("java")
    id("io.papermc.paperweight.userdev") version "2.0.0-beta.23"
}

// The only code compiled against the Paper server instead of its API. It is shaded into :paper and is not
// published on its own. Everything else must keep to paper-api.
dependencies {
    paperweight.paperDevBundle("1.21.8-R0.1-SNAPSHOT")
}

// Signatures of internals that only exist in Paper versions newer than the dev bundle. They are compiled against
// but never packaged: on older versions the calls fail with a LinkageError, which callers handle.
val stubs = sourceSets.create("stubs")

paperweight.addServerDependencyTo.set(
    listOf(configurations.compileOnly.get(), configurations[stubs.compileOnlyConfigurationName])
)

dependencies {
    compileOnly(stubs.output)
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

// Paper has run on Mojang mappings since 1.20.5, so the classes are used as compiled.
paperweight.reobfArtifactConfiguration = ReobfArtifactConfiguration.MOJANG_PRODUCTION
