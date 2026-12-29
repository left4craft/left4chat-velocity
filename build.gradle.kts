plugins {
    java
    alias(libs.plugins.shadow)
}

group = "me.sisko"
version = "2.4.0"
description = "Cross-server join/leave/switch announcements, server alias commands, Patron sync, and Redis presence bridge for the Left4Craft proxy"

java {
    // Velocity's own class files are major version 69 (Java 25), so the
    // compiler has to be at least 25 to read them.
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

dependencies {
    // Provided by the proxy. Also puts gson, adventure, guice, slf4j and
    // snakeyaml on the compile classpath transitively -- all of which Velocity
    // ships, so none of them get shaded.
    compileOnly(libs.velocity.api)
    annotationProcessor(libs.velocity.api)

    // LiteBans publishes no public Maven artifact, so this is the `litebans.api`
    // package lifted straight out of LiteBans.jar 2.19.0. Regenerate with:
    //   unzip -q LiteBans.jar 'litebans/api/*' -d /tmp/lb && (cd /tmp/lb && jar cf litebans-api-<ver>.jar litebans)
    compileOnly(files("libs/litebans-api-2.19.0.jar"))

    // NuVotifier's JitPack builds have been broken for every 2.7.x tag, so this
    // is the Vote model and Velocity event lifted from the release jar:
    //   curl -LO https://github.com/NuVotifier/NuVotifier/releases/download/v2.7.3/nuvotifier.jar
    //   unzip nuvotifier.jar 'com/vexsoftware/votifier/velocity/event/*' 'com/vexsoftware/votifier/model/Vote.class' -d nv
    //   (cd nv && jar cf ../nuvotifier-api-<ver>.jar com)
    compileOnly(files("libs/nuvotifier-api-2.7.3.jar"))

    // Provided by LuckPerms on the proxy, for the Patron sync.
    compileOnly(libs.luckperms.api)

    implementation(libs.jedis)

    // Velocity ships SnakeYAML, but shading our own copy costs ~330 KB and
    // removes any dependence on what the proxy happens to expose to plugins.
    implementation(libs.snakeyaml)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
    // Velocity's, so the tests parse with the same gson the proxy runs.
    testImplementation(libs.velocity.api)
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.add("-Xlint:all")
}

tasks.test {
    useJUnitPlatform()
}

tasks.shadowJar {
    archiveClassifier = ""

    // Jedis and its transitive deps must not collide with anything else on the
    // proxy classpath (LuckPerms and TAB both ship Redis clients of their own).
    listOf(
        "redis.clients",
        "org.apache.commons.pool2",
        "org.json",
        "io.github.resilience4j",
        "io.vavr",
        "org.yaml.snakeyaml",
    ).forEach { relocate(it, "me.sisko.left4chat.lib.$it") }

    // Velocity already provides these; bundling them risks classloader conflicts.
    dependencies {
        exclude(dependency("org.slf4j:.*"))
        exclude(dependency("com.google.code.gson:.*"))
        // Compile-time-only annotation stubs dragged in transitively.
        exclude(dependency("com.google.errorprone:.*"))
    }

    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/maven/**")
    exclude("com/google/errorprone/**")
    mergeServiceFiles()
}

tasks.build {
    dependsOn(tasks.shadowJar)
}

tasks.jar {
    // Only the shaded jar is publishable; keep the thin one out of the way.
    archiveClassifier = "thin"
}
