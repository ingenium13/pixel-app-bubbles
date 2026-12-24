import java.util.Properties

plugins {
    id("com.android.application")
}

android {
    namespace = "com.quickbubble"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.quickbubble"
        minSdk = 33
        targetSdk = 37
        versionCode = (project.findProperty("appVersionCode") as String?)?.toIntOrNull() ?: 20000
        versionName = (project.findProperty("appVersionName") as String?)?.takeIf { it.isNotBlank() } ?: "2.0.0"
    }

    signingConfigs {
        val keystorePropsFile = rootProject.file("keystore.properties")
        val keystoreProps = Properties().apply {
            if (keystorePropsFile.exists()) {
                keystorePropsFile.inputStream().use { load(it) }
            }
        }
        val keystorePath = System.getenv("KEYSTORE_PATH") ?: keystoreProps.getProperty("storeFile")
        val resolvedKeystore = keystorePath?.takeIf { it.isNotBlank() }?.let { rootProject.file(it) }
        if (resolvedKeystore != null && resolvedKeystore.exists()) {
            create("release") {
                storeFile = resolvedKeystore
                storePassword = System.getenv("KEYSTORE_PASSWORD") ?: keystoreProps.getProperty("storePassword")
                keyAlias = System.getenv("KEY_ALIAS") ?: keystoreProps.getProperty("keyAlias")
                keyPassword = System.getenv("KEY_PASSWORD") ?: keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("io.github.libxposed:service:102.0.0")

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.recyclerview:recyclerview:1.2.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("io.github.libxposed:api:102.0.0")
}
