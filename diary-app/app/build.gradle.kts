import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

// 배포용 서명 정보가 든 파일의 경로. 없으면 서명 설정을 건너뛰므로 키가 없는 곳에서도 디버그 빌드가 된다.
val signingProperties = providers.gradleProperty("diarySigningProperties").orNull?.let { path ->
    Properties().apply { file(path).inputStream().use(::load) }
}

// Mac에서 화면 테스트가 가끔 영원히 멈추는 Robolectric의 문제를 피한다. 이유는 tmpfile_fix.c에 있다.
val onMac = System.getProperty("os.name").startsWith("Mac")
val tmpfileFixLibrary = layout.buildDirectory.file("test-native/libtmpfile_fix.dylib")
val tmpfileFix by tasks.registering(Exec::class) {
    val source = layout.projectDirectory.file("src/test/native/tmpfile_fix.c")
    inputs.file(source)
    outputs.file(tmpfileFixLibrary)
    commandLine("xcrun", "clang", "-dynamiclib", "-Wall", "-Werror", "-o", tmpfileFixLibrary.get().asFile.path, source.asFile.path)
}

android {
    namespace = "com.localdiary.app"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }
    // 지정하지 않으면 AGP가 설치되지 않은 36.0.0을 찾는다.
    buildToolsVersion = "37.0.0"

    defaultConfig {
        // 첫 배포 뒤에는 바꾸지 않는다. 바꾸면 다른 앱으로 설치되어 기존 일기가 보이지 않는다.
        applicationId = "com.localdiary.app"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }

    val releaseSigning = signingProperties?.let { properties ->
        fun value(key: String) = requireNotNull(properties.getProperty(key)) { "서명 설정 파일에 $key 값이 없습니다." }
        signingConfigs.create("release") {
            storeFile = file(value("storeFile"))
            storePassword = value("storePassword")
            keyAlias = value("keyAlias")
            keyPassword = value("keyPassword")
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            // 디버그에서 시험한 코드와 배포하는 코드를 같게 한다.
            isMinifyEnabled = false
            signingConfig = releaseSigning
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "1g"
                if (onMac) {
                    it.dependsOn(tmpfileFix)
                    it.environment("DYLD_INSERT_LIBRARIES", tmpfileFixLibrary.get().asFile.path)
                }
                // Robolectric이 JDK 17 이상에서 요구하는 설정: https://robolectric.org/getting-started/
                it.jvmArgs(
                    "--add-opens=java.base/java.lang=ALL-UNNAMED",
                    "--add-opens=java.base/java.util=ALL-UNNAMED",
                    "--add-opens=java.base/java.io=ALL-UNNAMED",
                    "--add-opens=java.base/java.net=ALL-UNNAMED",
                    "--add-opens=java.base/java.security=ALL-UNNAMED",
                    "--add-opens=java.base/java.text=ALL-UNNAMED",
                    "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
                    "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED",
                    "--add-opens=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED",
                )
            }
        }
    }
}

// DB 구조를 바꿀 때 이전 구조와 비교할 수 있도록 버전마다 스키마 파일을 남긴다.
room {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.compose.material3)
    ksp(libs.androidx.room.compiler)

    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.compose.ui.test.junit4)
    // 테스트에서 화면 조각을 띄울 빈 액티비티를 디버그 앱에만 넣는다.
    debugImplementation(platform(libs.compose.bom))
    debugImplementation(libs.compose.ui.test.manifest)
}
