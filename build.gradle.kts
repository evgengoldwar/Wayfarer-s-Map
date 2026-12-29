
plugins {
    id("com.gtnewhorizons.gtnhconvention")
}

plugins.withId("java") {
    val sets = extensions.getByType<SourceSetContainer>()
    val main = sets.getByName("main")
    val dev = sets.create("dev") {
        // Jabel and its compiler dependencies must share the same processor class loader.
        annotationProcessorPath = main.annotationProcessorPath
        compileClasspath += main.output + main.compileClasspath
        runtimeClasspath += main.output + main.runtimeClasspath
    }
    sets.named("test") {
        compileClasspath += dev.output
        runtimeClasspath += dev.output
    }

    val blockTest = providers.systemProperty("wayfarmap.3dMapTest").orNull
    val stress = providers.systemProperty("wayfarmap.devStress").orNull.toBoolean()
    if (blockTest.toBoolean() || blockTest.equals("file", ignoreCase = true) || stress) {
        tasks.withType<JavaExec>().configureEach {
            if (name.startsWith("runClient") || name.startsWith("runServer")) {
                classpath(dev.output)
                systemProperty("wayfarmap.3dMapTest", blockTest ?: "false")
                systemProperty("wayfarmap.devStress", stress)
            }
        }
    }
}
