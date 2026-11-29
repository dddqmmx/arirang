import com.android.build.api.dsl.ApplicationExtension

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val selfCheckApplicationId = "asia.nana7mi.arirang.selfcheck"
val arirangApplicationId = rootProject.extra["arirangApplicationId"] as String

fun buildConfigString(value: String): String = "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""

configure<ApplicationExtension> {
    namespace = selfCheckApplicationId
    compileSdk = 37

    defaultConfig {
        applicationId = selfCheckApplicationId
        minSdk = 34
        targetSdk = 37
        versionCode = 2
        versionName = "0.3.1-experimental"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "TARGET_PACKAGE_NAME", buildConfigString(arirangApplicationId))
    }

    @Suppress("UnstableApiUsage")
    androidResources {
        localeFilters += listOf(
            "en",
            "zh-rCN",
            "ja"
        )
    }

    sourceSets.getByName("main").kotlin.srcDir(rootProject.file("diagnostics-contract/src/main/java"))

    buildFeatures {
        buildConfig = true
        compose = true
    }

    testOptions {
        unitTests {
            // The runner and the report are Android-free; their tests read strings off a stubbed
            // android.jar and never touch a device.
            isReturnDefaultValues = true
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
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/DEPENDENCIES"
            excludes += "META-INF/LICENSE*"
            excludes += "META-INF/NOTICE*"
            excludes += "META-INF/maven/**"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.material)
    implementation(libs.play.services.location)
    implementation(libs.play.services.ads.identifier)
    implementation(libs.play.services.appset)

    debugImplementation(libs.androidx.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.json)
}
