import java.util.Properties

plugins { id("com.android.application") }

val signingPropsFile = rootProject.file("signing.properties")
val signingProps = Properties().apply {
    if (signingPropsFile.exists()) {
        signingPropsFile.inputStream().use(::load)
    }
}
val configuredAppId = signingProps.getProperty("applicationId")?.trim()?.takeIf { it.isNotEmpty() }
    ?: (findProperty("smlApplicationId") as? String)?.trim()?.takeIf { it.isNotEmpty() }
    ?: "com.kurlander.simplemedialauncher"
val configuredVersionCode = (findProperty("smlVersionCode") as? String)?.trim()?.toIntOrNull() ?: 3
val configuredVersionName = (findProperty("smlVersionName") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: "0.3.0-dev"

android {
    namespace = "com.kurlander.simplemedialauncher"
    compileSdk = 36
    defaultConfig {
        applicationId = configuredAppId
        minSdk = 29
        targetSdk = 36
        versionCode = configuredVersionCode
        versionName = configuredVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        val storePath = signingProps.getProperty("storeFile")?.trim()
        if (!storePath.isNullOrEmpty()) {
            create("release") {
                storeFile = file(storePath)
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            // Never sign release builds with the debug key.
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { buildConfig = true }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.media3:media3-exoplayer:1.6.1")
    implementation("androidx.media3:media3-ui:1.6.1")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
}
