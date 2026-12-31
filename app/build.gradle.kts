import java.util.Properties

plugins {
    id("com.android.application")
}

// 正式签名配置：本地读项目根目录的 keystore.properties，
// GitHub Actions 里由工作流用仓库 Secrets 生成这个文件。
// 没有这个文件时（比如别人克隆下来自己编译）自动退回 debug 签名，能正常构建。
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}
val hasReleaseSigning = keystorePropsFile.exists()

android {
    namespace = "app.boxadb"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.boxadb"
        minSdk = 26
        targetSdk = 35
        versionCode = 10
        versionName = "0.1.9"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            isMinifyEnabled = false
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
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    // 纯 Kotlin 实现的 ADB 协议客户端，不需要 adb 二进制、不需要电脑。
    // 手机直接连盒子的 5555 端口说话：连接、授权、推送 APK、执行安装。
    implementation("dev.mobile:dadb:1.2.10")
    testImplementation("junit:junit:4.13.2")
}
