plugins {
    java
    application
}

group = "symprobe"
version = "1.0.0"

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.ow2.asm:asm-tree:9.9.1")
    implementation("tools.aqua:z3-turnkey:4.14.1")
    implementation("info.picocli:picocli:4.7.7")
    implementation("com.google.code.gson:gson:2.13.2")

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    // Used to run the JUnit tests that the tool itself generates.
    testImplementation("org.junit.platform:junit-platform-launcher:1.11.4")
}

application {
    mainClass = "symprobe.Main"
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 17
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Xlint:-processing", "-Werror"))
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

/** Self-contained executable jar: `java -jar build/libs/symprobe.jar`. */
val fatJar = tasks.register<Jar>("fatJar") {
    group = "build"
    description = "Builds a runnable jar including all dependencies."
    archiveFileName = "symprobe.jar"
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest { attributes("Main-Class" to application.mainClass.get()) }
    from(sourceSets.main.get().output)
    from(configurations.runtimeClasspath.map { files -> files.map { if (it.isDirectory) it else zipTree(it) } })
    exclude("META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA", "module-info.class", "META-INF/versions/*/module-info.class")
}

tasks.assemble {
    dependsOn(fatJar)
}
