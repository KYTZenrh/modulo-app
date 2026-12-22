plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin { jvmToolchain(17) }

application {
    // `gradlew :source-youtube:run --args="<videoId> [...]"` resolves tracks from this PC (no device needed).
    mainClass.set("dev.modulo.source.youtube.ProbeKt")
}

dependencies {
    api(project(":source-api"))
    implementation(libs.okhttp)
    implementation(libs.serialization.json)
    implementation(libs.newpipe.extractor)
    implementation(libs.innertubex)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.content.negotiation)
    implementation(libs.ktor.encoding)
    implementation(libs.ktor.json)
    testImplementation(libs.junit)
}
