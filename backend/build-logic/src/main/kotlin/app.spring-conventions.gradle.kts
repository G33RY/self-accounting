// The Spring Boot application module.
import org.springframework.boot.gradle.tasks.bundling.BootJar

plugins {
    id("app.kotlin-conventions")
    id("org.jetbrains.kotlin.plugin.spring")
    id("org.springframework.boot")
}

val libs = the<VersionCatalogsExtension>().named("libs")

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xjsr305=strict")
    }
}

dependencies {
    // Gradle-native BOM imports. Not the io.spring.dependency-management plugin: it leaks BOM
    // constraints into detached configurations and breaks Kotlin's incremental-compilation classpath.
    "implementation"(platform(libs.findLibrary("spring-boot-dependencies").get()))
}

tasks.named<BootJar>("bootJar") {
    archiveFileName = "app.jar"
}

// Only the runnable jar is deployed; the plain jar would sit next to it in build/libs.
tasks.named<Jar>("jar") {
    enabled = false
}
