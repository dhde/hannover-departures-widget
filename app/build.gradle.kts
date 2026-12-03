import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "de.dhde.hannover.departures.widget"
    compileSdk = 37

    // Erzeugt die Sprachliste für die Pro-App-Sprache von Android 13+ (Einstellungen → Apps → Sprache)
    // automatisch aus den values-xx-Ordnern; Standardsprache steht in res/resources.properties.
    androidResources {
        generateLocaleConfig = true
    }

    // In-App-Sprachauswahl: Play darf die Sprachen im App-Bundle NICHT nach Gerätesprache aufteilen,
    // sonst fehlen die Texte, wenn jemand in den Optionen eine andere Sprache wählt.
    bundle {
        language {
            enableSplit = false
        }
    }

    defaultConfig {
        applicationId = "de.dhde.hannover.departures.widget"
        minSdk = 26
        targetSdk = 36
        versionCode = 42
        versionName = "1.12.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        create("release") {
            val properties = Properties()
            val localPropertiesFile = project.rootProject.file("local.properties")
            if (localPropertiesFile.exists()) {
                properties.load(localPropertiesFile.inputStream())
            }

            storeFile = file("release.keystore")
            storePassword = properties.getProperty("signing.storePassword") ?: ""
            keyAlias = properties.getProperty("signing.keyAlias") ?: ""
            keyPassword = properties.getProperty("signing.keyPassword") ?: ""
        }
    }

    buildTypes {
        debug {
            // Parallel zur Play-Version installierbar (eigene Paket-ID, eigene Daten).
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        // Wie release (R8, nicht debuggable), aber mit Debug-Key und .debug-Paket-ID:
        // für realistische Performance-Messungen parallel zur Play-Version.
        create("staging") {
            initWith(getByName("release"))
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-staging"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            ndk {
                debugSymbolLevel = "FULL"
            }
        }
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.19.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation(platform("androidx.compose:compose-bom:2026.08.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // ViewModel & Coroutines
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    // Glance für das Widget
    implementation("androidx.glance:glance-appwidget:1.1.1")
    implementation("androidx.glance:glance-material3:1.1.1")
    implementation("androidx.glance:glance-appwidget-proto:1.1.1")
    implementation("androidx.glance:glance-appwidget-external-protobuf:1.1.1")

    // Retrofit für die Abfahrtszeiten-API
    // Retrofit 3.0 bewusst nicht dabei: OkHttp-4.12-Sprung will separat getestet werden.
    implementation("com.squareup.retrofit2:retrofit:2.9.0")
    implementation("com.squareup.retrofit2:converter-gson:2.9.0")

    // DataStore für Caching und Favoriten
    implementation("androidx.datastore:datastore-preferences:1.2.1")

    // Location / Play Services für GPS
    implementation("com.google.android.gms:play-services-location:21.4.0")

    // WorkManager für periodisches Widget-Update
    implementation("androidx.work:work-runtime-ktx:2.11.2")

    implementation("androidx.fragment:fragment-ktx:1.9.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    // Unit-Tests (JVM, kein Android-Context)
    testImplementation("junit:junit:4.13.2")
}
