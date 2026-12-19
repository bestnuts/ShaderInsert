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

    // Iris가 jar 안에 넣어 런타임에 제공한다. 같은 버전으로 컴파일만 하고 우리 jar에는 넣지 않는다.
    compileOnly("org.anarres:jcpp:1.4.14")
    testImplementation("org.anarres:jcpp:1.4.14")
    // glsl-transformer도 Iris가 넣어 둔 것과 같은 버전이다(Central 배포본과 클래스가 같고 fabric.mod.json만 다르다).
    compileOnly("io.github.douira:glsl-transformer:3.0.0-pre3")
    testImplementation("io.github.douira:glsl-transformer:3.0.0-pre3")

    testImplementation(platform("org.junit:junit-bom:5.12.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    // 테스트 클래스패스의 Minecraft log4j 설정이 작업 폴더에 logs/를 만든다. 프로젝트 루트를 더럽히지 않게 build 아래에서 실행한다.
    val testRunDir = layout.buildDirectory.dir("test-run")
    workingDir(testRunDir)
    doFirst { testRunDir.get().asFile.mkdirs() }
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

// LGPL-3.0은 GPL-3.0에 덧붙는 조건이므로 두 원문을 jar에 함께 넣는다.
tasks.jar {
    from(files("COPYING", "COPYING.LESSER")) {
        rename { "${it}_${project.base.archivesName.get()}" }
    }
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
