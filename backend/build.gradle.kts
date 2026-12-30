// The jOOQ codegen plugin is loaded here, once for the whole build, so app applying it does not give
// app a classloader of its own (the Kotlin plugin must be loaded only once, kotlin-backend-foundation §02).
plugins {
    base
    alias(libs.plugins.jooq.codegen) apply false
}

// The deploy scripts' own tests (deploy/test), part of `check` so `./gradlew build` runs them and a
// failing one fails the build. They need Docker, as the app's integration tests do. Each runs again
// only when a deploy file, the app's settings or the app jar changed.
val deployDir = layout.projectDirectory.dir("../deploy")
val deployFiles = files(deployDir.asFileTree.matching { exclude("**/config/**") })
val appSettings = layout.projectDirectory.file("app/src/main/resources/application.yaml")

val deployTests =
    listOf("app-env", "compose-config", "install-env").map { name ->
        tasks.register<Exec>("deployTest-$name") {
            group = LifecycleBasePlugin.VERIFICATION_GROUP
            description = "Runs deploy/test/$name-test.sh"
            inputs.files(deployFiles, appSettings).withPathSensitivity(PathSensitivity.RELATIVE)
            outputs.file(layout.buildDirectory.file("deploy-tests/$name.passed"))
            commandLine("bash", deployDir.file("test/$name-test.sh").asFile.path)
            val marker = layout.buildDirectory.file("deploy-tests/$name.passed")
            doLast { marker.get().asFile.apply { parentFile.mkdirs() }.writeText("passed\n") }
        }
    }

val deployUpdateTest =
    tasks.register<Exec>("deployTest-update") {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description = "Runs deploy/test/update-test.sh on an image around the app jar"
        dependsOn(":app:bootJar")
        // Six app starts: not at the same time as the app's own Testcontainers tests.
        mustRunAfter(":app:test")
        val jar = layout.projectDirectory.file("app/build/libs/app.jar")
        inputs.files(deployFiles).withPathSensitivity(PathSensitivity.RELATIVE)
        inputs.file(jar).withPathSensitivity(PathSensitivity.NONE)
        outputs.file(layout.buildDirectory.file("deploy-tests/update.passed"))
        commandLine("bash", deployDir.file("test/update-test.sh").asFile.path, "--jar", jar.asFile.path)
        val marker = layout.buildDirectory.file("deploy-tests/update.passed")
        doLast { marker.get().asFile.apply { parentFile.mkdirs() }.writeText("passed\n") }
    }

tasks.named(LifecycleBasePlugin.CHECK_TASK_NAME) {
    dependsOn(deployTests, deployUpdateTest)
}
