import com.vanniktech.maven.publish.MavenPublishBaseExtension

plugins {
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false
    alias(libs.plugins.kotlinMultiplatform) apply  false
    alias(libs.plugins.vanniktech.mavenPublish) apply false
    alias(libs.plugins.kotlin.cocoapods) apply false
}

// Sign publications only when a signing key is configured, so `publishToMavenLocal` works on a
// developer machine without a PGP key. Releases to Maven Central must provide the key (Central rejects
// unsigned artifacts), for example through ORG_GRADLE_PROJECT_signingInMemoryKey.
val hasSigningKey = listOf("signingInMemoryKey", "signing.keyId", "signing.gnupg.keyName")
    .any { providers.gradleProperty(it).isPresent }

subprojects {
    plugins.withId("com.vanniktech.maven.publish") {
        extensions.configure<MavenPublishBaseExtension> {
            if (hasSigningKey) signAllPublications()
        }
    }
}
