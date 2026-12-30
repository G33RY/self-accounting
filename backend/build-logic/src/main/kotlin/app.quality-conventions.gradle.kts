// Static checks in `./gradlew build`: formatting (spotless with ktlint, `./gradlew spotlessApply` fixes
// it) and detekt with config/detekt/detekt.yml, without a baseline: every finding fails the build.
import io.gitlab.arturbosch.detekt.Detekt

plugins {
    id("io.gitlab.arturbosch.detekt")
    id("com.diffplug.spotless")
}

val libs = the<VersionCatalogsExtension>().named("libs")
val ktlintVersion = libs.findVersion("ktlint").get().requiredVersion

// ktlint owns formatting; detekt's own formatting rule set stays off so the two never disagree.
spotless {
    kotlin {
        target("src/**/*.kt")
        targetExclude("**/generated/**")
        ktlint(ktlintVersion)
        // detekt's MaxLineLength owns the 140-character limit. ktlint still wraps what it can, but in
        // format mode it also reports lines from its intermediate passes that the final output no
        // longer has, so its own check would fail on correctly formatted files.
        suppressLintsFor {
            step = "ktlint"
            shortCode = "standard:max-line-length"
        }
    }
    kotlinGradle {
        target("*.gradle.kts")
        ktlint(ktlintVersion)
    }
}

detekt {
    config.setFrom(rootProject.layout.projectDirectory.file("config/detekt/detekt.yml"))
    buildUponDefaultConfig = true
}

// detekt 1.23 cannot parse a JDK 25 target; this only sets the API level it resolves references against.
tasks.withType<Detekt>().configureEach {
    jvmTarget = "21"
    exclude("**/generated/**")
}

// ForbiddenMethodCall (the clock rule) needs type resolution, which only the per-source-set tasks
// (detektMain, detektTest, detektTestFixtures) have. They cover every source, so the plugin's plain
// `detekt` task (same rules without type resolution) would only report the same findings again.
val typeResolved = tasks.withType<Detekt>().matching { it.name != "detekt" }
tasks.named("check") {
    dependsOn(typeResolved)
}
tasks.named<Detekt>("detekt") {
    enabled = false
}
