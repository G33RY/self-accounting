// The jOOQ codegen plugin is loaded here, once for the whole build, so app applying it does not give
// app a classloader of its own (the Kotlin plugin must be loaded only once, kotlin-backend-foundation §02).
plugins {
    alias(libs.plugins.jooq.codegen) apply false
}
