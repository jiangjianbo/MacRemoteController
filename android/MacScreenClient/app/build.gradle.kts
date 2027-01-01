plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "com.macscreen.client"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.macscreen.client"
        minSdk = 26
        targetSdk = 35
        versionCode = 26
        versionName = "1.23-t87"   // T86-T87：视频/协议热路径优化（偏移解码/零分配 H264Au/非阻塞解码器/单次编码广播/动态捕获）与输入批处理合并、no-ack 回执优化、日志 I/O 复用；设置→应用 可核对
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    packaging {
        resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/DEPENDENCIES")
    }
}

// core 引入的 org.json:json 仅用于 JVM 单测；运行时使用 Android 平台内置的 org.json
configurations.all {
    exclude(group = "org.json", module = "json")
}

dependencies {
    implementation(project(":core"))

    // Material 3 界面组件（T66，经用户批准入白名单）：MaterialToolbar/RecyclerView/
    // Snackbar/BottomSheet/MaterialSwitch/ExposedDropdownMenu 等。
    // 1.13：materialButtonTonalStyle 等 tonal/elevated 按钮 attr 自 1.13 才提供；
    // aar-metadata minCompileSdk=1 无 compileSdk 门槛，compileSdk 35 满足。
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.13.0")

    // 平台标准扫码：CameraX + ML Kit Barcode
    val camerax = "1.3.4"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation("com.google.mlkit:barcode-scanning:17.2.0")
}
