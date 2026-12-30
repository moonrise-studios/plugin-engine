plugins {
    id("java")
    id("maven-publish")
    id("com.gradleup.shadow") version("9.2.2")
}

var id = "plugin-engine-telemetry"
var domain = "gg.moonrise.engine"
var apiVersion = "1.11.0"

description = "Lightweight anonymous usage statistics for Minecraft plugins, without dependencies"

repositories {
    maven("https://repo1.maven.org/maven2/")
    mavenCentral()
}

dependencies {
    // Testing
    testImplementation(platform("org.junit:junit-bom:5.12.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("com.fasterxml.jackson.core:jackson-databind:2.18.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }

    withSourcesJar()
    withJavadocJar()
}

tasks.shadowJar {
    archiveBaseName.set(id)
    archiveVersion.set(apiVersion)
    archiveClassifier.set("")
}

tasks.test {
    useJUnitPlatform()
}

// Both tools run against the published jar instead of the class directory.
val artifactClasspath = files(tasks.shadowJar, sourceSets.test.get().output)

tasks.register<JavaExec>("integrationDriver") {
    description = "Sends real reports to the collector in TELEMETRY_ENDPOINT with the write key in TELEMETRY_KEY."
    group = "verification"
    classpath = artifactClasspath
    mainClass = "gg.moonrise.engine.telemetry.tool.IntegrationDriver"
}

tasks.register<JavaExec>("footprint") {
    description = "Measures memory, threads and allocation of many clients under load."
    group = "verification"
    classpath = artifactClasspath
    mainClass = "gg.moonrise.engine.telemetry.tool.Footprint"
    jvmArgs("-Xmx1g", "-XX:+UseG1GC")
}

publishing {
    publications {
        create<MavenPublication>("mavenJava") {
            from(components["shadow"])
            artifact(tasks.named<Jar>("sourcesJar"))
            artifact(tasks.named<Jar>("javadocJar"))

            groupId = domain
            artifactId = id
            version = apiVersion

            pom {
                name.set(id)
                description.set(project.description)
                url.set("https://github.com/moonrise-studios/plugin-engine")

                licenses {
                    license {
                        name.set("The MIT License")
                        url.set("https://opensource.org/licenses/MIT")
                    }
                }

                developers {
                    developer {
                        id.set("ericlmao")
                        name.set("Eric")
                    }
                }
            }
        }
    }
}
