import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) load(keystorePropsFile.inputStream())
}

android {
    namespace = "com.viplhim.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.viplhim.app"
        minSdk = 26
        targetSdk = 34
        val buildNumber = providers.gradleProperty("viplhim.buildNumber").orNull?.toIntOrNull() ?: 0
        versionCode = 40 + buildNumber
        versionName = providers.gradleProperty("viplhim.versionName").orNull ?: "4.0.0"

        // Cambiá esto por tu dominio real (o configurá VIPLHIM_INVITE_BASE en gradle/CI)
        val inviteBase = System.getenv("VIPLHIM_INVITE_BASE")
            ?: project.findProperty("viplhim.inviteBase")?.toString()
            ?: "https://TU-DOMINIO.com"
        val inviteBaseLiteral = "\"" + inviteBase.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        buildConfigField("String", "INVITE_BASE", inviteBaseLiteral)
        manifestPlaceholders["inviteHost"] = inviteBase.removePrefix("https://").removePrefix("http://").substringBefore("/")
    }

    signingConfigs {
        create("release") {
            val storePath = System.getenv("VIPLHIM_KEYSTORE_PATH")
                ?: keystoreProps.getProperty("storeFile")
            if (!storePath.isNullOrBlank() && file(storePath).exists()) {
                storeFile = file(storePath)
                storePassword = System.getenv("VIPLHIM_KEYSTORE_PASS")
                    ?: keystoreProps.getProperty("storePassword", "")
                keyAlias = System.getenv("VIPLHIM_KEY_ALIAS")
                    ?: keystoreProps.getProperty("keyAlias", "viplhim")
                keyPassword = System.getenv("VIPLHIM_KEY_PASS")
                    ?: keystoreProps.getProperty("keyPassword", "")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val releaseSign = signingConfigs.getByName("release")
            if (releaseSign.storeFile != null) {
                signingConfig = releaseSign
            }
        }
        debug {
            applicationIdSuffix = ".debug"
            isMinifyEnabled = false
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("com.google.android.gms:play-services-nearby:19.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.github.lostromb.Concentus:Concentus:6c2328dc19")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
