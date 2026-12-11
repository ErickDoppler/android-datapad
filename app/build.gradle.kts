plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.datapad"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.datapad"
        minSdk = 28 // Android 9
        targetSdk = 35
        versionCode = 6
        versionName = "0.5"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    // Bouncy Castle and its neighbours each ship these.
    packaging {
        resources.excludes += setOf("META-INF/versions/**", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/DEPENDENCIES")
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
    implementation("androidx.core:core-ktx:1.15.0")

    // Windows / Samba shares in the file browser (Apache-2.0). Brings Bouncy
    // Castle (NTLM and SMB3 ciphers), SLF4J, mbassador and asn-one.
    implementation("com.hierynomus:smbj:0.14.0")

    // JVM unit tests only. android.jar's org.json is a stub that throws, so
    // the tests bring the real one; none of this ships in the APK.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
