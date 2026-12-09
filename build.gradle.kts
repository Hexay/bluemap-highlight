plugins {
    java
}

group = "bluemaphighlight"
version = "0.1.0"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.bluecolored.de/releases")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:1.21.11-R0.1-SNAPSHOT")
    // 2.8.x ships Java 25 class files; 2.7 is the same surface for everything used here
    compileOnly("de.bluecolored:bluemap-api:2.7.8")
    // on the server classpath since vanilla 1.20.5 (region-file-compression=lz4)
    compileOnly("org.lz4:lz4-java:1.8.0")

    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("org.lz4:lz4-java:1.8.0")
    testImplementation("com.google.code.gson:gson:2.13.2")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
    options.encoding = "UTF-8"
}

tasks.test {
    useJUnitPlatform { excludeTags("bench") }
}

// ./gradlew bench -Pbench.dir=<region folder> [-Pbench.jvm=<flag>]
tasks.register<Test>("bench") {
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("bench") }
    val dir = providers.gradleProperty("bench.dir")
    val jvm = providers.gradleProperty("bench.jvm")
    systemProperty("bench.dir", dir.getOrElse(""))
    if (jvm.isPresent) jvmArgs(jvm.get())
    outputs.upToDateWhen { false }
    testLogging { showStandardStreams = true }
}

tasks.processResources {
    val pluginVersion = project.version.toString()
    inputs.property("version", pluginVersion)
    filesMatching("plugin.yml") { expand("version" to pluginVersion) }
}

tasks.jar {
    archiveBaseName.set("BlueMapHighlight")
}
