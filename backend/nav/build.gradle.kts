// NAV integrations: Online Számla v3 and eÁFA M2M clients. Depends on core for the domain types.
plugins {
    id("app.kotlin-conventions")
    id("app.quality-conventions")
    `java-test-fixtures`
}

val xjc: Configuration by configurations.creating

dependencies {
    implementation(project(":core"))
    implementation(libs.jaxb.api)
    runtimeOnly(libs.jaxb.runtime)
    xjc(libs.jaxb.xjc)
    xjc(libs.jaxb.runtime)
    testImplementation(testFixtures(project(":core")))
}

// JAXB classes for NAV's official XSDs (copied verbatim into src/main/resources/xsd, see SOURCES.md there).
// All schemas go into one xjc run so the shared NTCA common schema is generated once.
val xsdDir = layout.projectDirectory.dir("src/main/resources/xsd")
val xjcBindings = layout.projectDirectory.file("src/main/xjb/bindings.xjb")
val generatedJaxb = layout.buildDirectory.dir("generated/sources/xjc/java")

val generateJaxb by tasks.registering(JavaExec::class) {
    description = "Generates JAXB classes from the NAV Online Számla and eÁFA XSDs."
    classpath = xjc
    mainClass = "com.sun.tools.xjc.XJCFacade"
    inputs.dir(xsdDir)
    inputs.file(xjcBindings)
    outputs.dir(generatedJaxb)
    val outDir = generatedJaxb.get().asFile
    val xsd = xsdDir.asFile
    doFirst {
        outDir.deleteRecursively()
        outDir.mkdirs()
    }
    args(
        "-quiet",
        "-no-header",
        "-encoding",
        "UTF-8",
        "-extension",
        "-d",
        outDir.absolutePath,
        "-b",
        xjcBindings.asFile.absolutePath,
        // Order matters: the XSDs import by namespace without schemaLocation, so a namespace must be
        // parsed before the schema that imports it.
        xsd.resolve("ntca/common.xsd").absolutePath,
        xsd.resolve("osa/invoiceBase.xsd").absolutePath,
        xsd.resolve("osa/invoiceData.xsd").absolutePath,
        xsd.resolve("osa/invoiceApi.xsd").absolutePath,
        xsd.resolve("ear/earBase.xsd").absolutePath,
        xsd.resolve("ear/earData.xsd").absolutePath,
        xsd.resolve("ear/earAPI.xsd").absolutePath,
        xsd.resolve("ear/statementData.xsd").absolutePath,
    )
}

sourceSets.main {
    java.srcDir(generateJaxb)
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

// Live tests against the NAV TEST environment are tagged and only run with -PnavIntegration.
val navIntegration = providers.gradleProperty("navIntegration").isPresent

// The comparison with NAV's own eÁFA sample files (kept outside the repository) runs only with
// -PnavSamples and EAFA_NAV_SAMPLES_DIR; see src/test/resources/eafa-golden/README.md.
val navSamples = providers.gradleProperty("navSamples").isPresent

tasks.test {
    useJUnitPlatform {
        if (!navIntegration) excludeTags("nav-integration")
        if (!navSamples) excludeTags("nav-samples")
    }
    if (navSamples) environment("EAFA_NAV_SAMPLES_DIR", providers.environmentVariable("EAFA_NAV_SAMPLES_DIR").getOrElse(""))
    if (navIntegration) {
        outputs.upToDateWhen { false }
        testLogging {
            events("passed", "skipped", "failed")
            showStandardStreams = true
        }
    }
}
