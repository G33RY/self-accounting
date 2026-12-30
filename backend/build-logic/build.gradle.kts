// Convention plugins shared by core, nav and app (kotlin-backend-foundation §02).
plugins {
    `kotlin-dsl`
}

dependencies {
    implementation(plugin(libs.plugins.kotlin.jvm))
    implementation(plugin(libs.plugins.kotlin.spring))
    implementation(plugin(libs.plugins.spring.boot))
    implementation(plugin(libs.plugins.detekt))
    implementation(plugin(libs.plugins.spotless))
}

/** The Maven coordinates of a plugin's marker artifact, so the catalog's plugin versions are the only ones. */
fun plugin(plugin: Provider<PluginDependency>) = plugin.map { "${it.pluginId}:${it.pluginId}.gradle.plugin:${it.version}" }
