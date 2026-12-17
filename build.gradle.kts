plugins {
    id("net.fabricmc.fabric-loom") version "1.20.2"
}

fun prop(name: String): String = providers.gradleProperty(name).get()

val minecraftVersion = prop("minecraft_version")
val loaderVersion = prop("loader_version")
val fabricApiVersion = prop("fabric_api_version")
val irisVersion = prop("iris_version")
val sodiumVersion = prop("sodium_version")

version = prop("mod_version")
group = prop("maven_group")

base {
    archivesName.set(providers.gradleProperty("archives_base_name"))
}

repositories {
    exclusiveContent {
        forRepository {
            maven("https://api.modrinth.com/maven") { name = "Modrinth" }
        }
        filter { includeGroup("maven.modrinth") }
    }
    maven("https://maven.caffeinemc.net/releases") { name = "CaffeineMC" }
    mavenCentral()
}

dependencies {
    minecraft("com.mojang:minecraft:$minecraftVersion")
    implementation("net.fabricmc:fabric-loader:$loaderVersion")
    implementation("net.fabricmc.fabric-api:fabric-api:$fabricApiVersion")

    // Iris 내부 클래스에 직접 mixin하므로 정확한 버전에 고정한다.
    implementation("maven.modrinth:sodium:$sodiumVersion")
    implementation("maven.modrinth:iris:$irisVersion")

    testImplementation(platform("org.junit:junit-bom:5.12.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
    withSourcesJar()
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
}

tasks.processResources {
    val props = mapOf(
        "version" to project.version.toString(),
        "minecraft_version" to minecraftVersion,
        "loader_version" to loaderVersion,
        "iris_version" to irisVersion,
    )
    inputs.properties(props)
    filesMatching("fabric.mod.json") { expand(props) }
}


// Minecraft에 --graphicsBackend를 넘긴다. Iris는 run/options.txt의 preferredGraphicsBackend를 읽으므로 그 값도 맞춘다.
val graphicsBackend = providers.gradleProperty("shaderinsert.graphics").orNull
require(graphicsBackend == null || graphicsBackend in setOf("default", "opengl", "vulkan")) {
    "shaderinsert.graphics must be default, opengl, or vulkan"
}

loom {
    runs {
        named("client") {
            if (graphicsBackend != null) {
                programArgs("--graphicsBackend", graphicsBackend)
            }
            // PoC: Iris가 덮어쓰는 파이프라인 ID/키를 로그로 확인한다.
            vmArg("-Dshaderinsert.poc.logPipelines=true")
            vmArg("-Dshaderinsert.poc.targets=entity_cutout")
        }
    }
}
