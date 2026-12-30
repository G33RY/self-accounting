// Pure domain module: tax rules, engines, classification, obligation calendar.
// No I/O and no framework dependencies, so every rule is unit-testable.
plugins {
    id("app.kotlin-conventions")
    id("app.quality-conventions")
    `java-test-fixtures`
}

detekt {
    // Core alone also forbids Money's implicit ISO rounding (docs/spring-platform-adoption.md §6.4).
    config.from(rootProject.layout.projectDirectory.file("config/detekt/core.yml"))
}

dependencies {
    // Money, CurrencyCode and ExchangeRate appear in core's public types, so callers see them too.
    api(platform(libs.platform.bom))
    api(libs.platform.core)
}
