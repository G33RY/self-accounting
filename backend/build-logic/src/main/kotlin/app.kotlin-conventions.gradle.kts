// Every module: Kotlin on the JDK 25 toolchain, warnings as errors, JUnit 6 with kotest assertions,
// and the golden-file switch.
plugins {
    id("org.jetbrains.kotlin.jvm")
}

val libs = the<VersionCatalogsExtension>().named("libs")
val kotlinBom = libs.findLibrary("kotlin-bom").get()

kotlin {
    jvmToolchain(25)
    compilerOptions {
        allWarningsAsErrors = true
    }
}

dependencies {
    // Keeps kotlin-reflect and the rest of org.jetbrains.kotlin on the compiler's version: the Spring
    // Boot BOM manages them at Boot's own, older Kotlin.
    "implementation"(platform(kotlinBom))
    "testImplementation"(platform(libs.findLibrary("junit-bom").get()))
    "testImplementation"(libs.findLibrary("junit-jupiter").get())
    "testImplementation"(libs.findLibrary("kotest-assertions").get())
    "testRuntimeOnly"(libs.findLibrary("junit-platform-launcher").get())
}

plugins.withId("java-test-fixtures") {
    dependencies {
        "testFixturesImplementation"(platform(kotlinBom))
    }
}

// Golden values (docs/spring-platform-adoption.md §10 step 0): each module's tests compare against
// src/test/resources/golden; -PgoldenUpdate=true rewrites the files from the current code.
tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // The build cache (gradle.properties) never stands in for a test run: a clean checkout runs every test.
    outputs.cacheIf("tests always run in a clean checkout") { false }
    val golden = layout.projectDirectory.dir("src/test/resources/golden")
    val goldenUpdate = providers.gradleProperty("goldenUpdate").orElse("false")
    inputs.property("goldenUpdate", goldenUpdate)
    systemProperty("golden.dir", golden.asFile.absolutePath)
    systemProperty("golden.update", goldenUpdate.get())
    if (goldenUpdate.get() == "true") outputs.upToDateWhen { false }
}
