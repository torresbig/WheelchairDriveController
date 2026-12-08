import java.util.Properties

plugins {
    alias(libs.plugins.android.application)

}

val smoovProperties = Properties().apply {
    val file = rootProject.file("smoov.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}

fun configuredMac(propertyName: String): String {
    val value = smoovProperties.getProperty(propertyName)?.trim().orEmpty()
    require(value.isEmpty() || value.matches(Regex("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}"))) {
        "Invalid local MAC address in $propertyName"
    }
    return value.uppercase()
}

android {
    namespace = "com.torres.smoovcontroller"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.torres.smoovcontroller"
        minSdk = 23
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "SMOOV_POWER_UNIT_MAC", "\"${configuredMac("smoov.powerUnitMac")}\"")
        buildConfigField("String", "SMOOV_CONTROL_UNIT_MAC", "\"${configuredMac("smoov.controlUnitMac")}\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }


}

dependencies {
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation(libs.androidx.security.crypto)
    implementation(libs.zxing.android.embedded)
    testImplementation(libs.junit)
    testImplementation("org.robolectric:robolectric:4.15.1")
    testImplementation("org.mockito:mockito-core:5.20.0")
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}
