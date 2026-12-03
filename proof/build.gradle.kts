plugins { alias(libs.plugins.kotlin.jvm) }

kotlin { jvmToolchain(25) }

dependencies {
    testImplementation(project(":given"))
    testImplementation(project(":fixed"))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.lincheck)
    testImplementation(libs.coroutines)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    useJUnitPlatform { excludeTags("race-proof", "throughput") }
    jvmArgs("-XX:+EnableDynamicAgentLoading")
}

tasks.register<Test>("raceProof") {
    group = "verification"
    description = "Run the race scenario for the selected indexer"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("race-proof") }
    // Keep finished threads alive while Lincheck builds its failure trace.
    maxHeapSize = "8g"
    jvmArgs(
        "-XX:+EnableDynamicAgentLoading",
        "-XX:+UnlockExperimentalVMOptions",
        "-XX:+UseEpsilonGC"
    )
    systemProperty("kfd.target", providers.gradleProperty("kfd.target").getOrElse("given"))
    testLogging { showStandardStreams = true }
    outputs.upToDateWhen { false }
}

tasks.register<Test>("throughput") {
    group = "verification"
    description = "Measure indexer throughput without running the race proof"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("throughput") }
    testLogging { showStandardStreams = true }
    outputs.upToDateWhen { false }
}
