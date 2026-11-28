import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Codes Xtream : variables d'environnement (secrets GitHub) en priorité,
// sinon fichier secrets.properties à la racine du projet.
val secrets = Properties().apply {
    val f = rootProject.file("secrets.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun secret(key: String): String {
    val v = System.getenv(key)?.takeIf { it.isNotBlank() } ?: secrets.getProperty(key, "")
    return v.replace("\\", "\\\\").replace("\"", "\\\"")
}

android {
    namespace = "ch.ilyas.iptvtv"
    compileSdk = 35

    defaultConfig {
        applicationId = "ch.ilyas.iptvtv"
        minSdk = 21
        targetSdk = 34
        // Numéro de version = numéro du build GitHub (toujours croissant) : sert au bouton "Mise à jour".
        val build = System.getenv("BUILD_NUMBER")?.toIntOrNull() ?: 1
        versionCode = build
        versionName = "1.$build"
        buildConfigField("String", "XT_URL", "\"${secret("XT_URL")}\"")
        buildConfigField("String", "XT_USER", "\"${secret("XT_USER")}\"")
        buildConfigField("String", "XT_PASS", "\"${secret("XT_PASS")}\"")
        buildConfigField("String", "OWNER_NAME", "\"Noa Wasem\"")
    }

    // Signature : la clé "debug" de la machine qui compile. Sur GitHub, elle est gardée
    // en cache d'un build à l'autre pour que les mises à jour s'installent par-dessus.
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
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
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    val media3 = "1.5.0"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    // Décodeur audio FFmpeg (Dolby AC3/E-AC3, DTS, TrueHD, MP2…) quand la TV ne sait pas les lire.
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:$media3+1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.13")
}
