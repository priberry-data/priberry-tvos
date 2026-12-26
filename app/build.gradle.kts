import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// local.properties is never committed. Besides sdk.dir it may hold your own edition's settings:
// mine.applicationId, mine.versionSuffix, home.name, weather.lat, weather.lon, weather.place.
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// The "mine" edition (your own) exists only on a machine that has app/src/mine (git-ignored): your own
// app artwork and defaults. Everyone else builds the open edition.
val hasMine = file("src/mine").isDirectory

android {
    namespace = "com.priberry.tvos"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.priberry.tvos"
        minSdk = 28
        targetSdk = 34
        versionCode = 5
        versionName = "3.1.1"
    }

    // The public edition is signed with Priberry's own release key when this machine has it
    // (release.storeFile and release.passwordFile in local.properties; both stay off git).
    // Without them it falls back to the debug key, so anyone can still build and try it.
    val releaseStore = localProps.getProperty("release.storeFile")?.let { file(it) }?.takeIf { it.isFile }
    val releasePassword = localProps.getProperty("release.passwordFile")?.let { file(it) }?.takeIf { it.isFile }?.readText()?.trim()
    signingConfigs {
        if (releaseStore != null && releasePassword != null) {
            create("release") {
                storeFile = releaseStore
                storePassword = releasePassword
                keyAlias = localProps.getProperty("release.keyAlias", "priberry-tvos")
                keyPassword = releasePassword
            }
        }
    }

    flavorDimensions += "edition"
    productFlavors {
        // The public build: nothing personal in it. A new TV starts blank and opens Customise once.
        create("open") {
            dimension = "edition"
            applicationId = "com.priberry.tvos"
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            buildConfigField("boolean", "PUBLIC", "true")
            buildConfigField("String", "HOME_NAME", "\"\"")
            buildConfigField("double", "WEATHER_LAT", "0.0")
            buildConfigField("double", "WEATHER_LON", "0.0")
            buildConfigField("String", "WEATHER_PLACE", "\"\"")
        }
        if (hasMine) {
            create("mine") {
                dimension = "edition"
                applicationId = localProps.getProperty("mine.applicationId", "com.priberry.tvos.mine")
                versionNameSuffix = localProps.getProperty("mine.versionSuffix", "-mine")
                // Your own TV already has this app signed with the debug key; a new key would mean uninstalling.
                signingConfig = signingConfigs.getByName("debug")
                buildConfigField("boolean", "PUBLIC", "false")
                buildConfigField("String", "HOME_NAME", "\"${localProps.getProperty("home.name", "")}\"")
                buildConfigField("double", "WEATHER_LAT", localProps.getProperty("weather.lat", "0.0"))
                buildConfigField("double", "WEATHER_LON", localProps.getProperty("weather.lon", "0.0"))
                buildConfigField("String", "WEATHER_PLACE", "\"${localProps.getProperty("weather.place", "")}\"")
            }
        }
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}
