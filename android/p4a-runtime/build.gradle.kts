plugins {
    id("com.android.library")
}

val useRuntimeStubs = (findProperty("pge.useRuntimeStubs") as? String)?.toBoolean() ?: true

android {
    namespace = "com.pge.runtime"
    compileSdk = 34

    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
    }

    sourceSets {
        getByName("main") {
            if (useRuntimeStubs) {
                java.srcDir("src/stub/java")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.annotation:annotation:1.8.2")
}
