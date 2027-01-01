// AGP 9는 Kotlin을 내장하므로 kotlin-android 플러그인을 쓰지 않는다.
// 컴파일에 쓰는 Kotlin 버전은 아래 Compose 플러그인의 버전을 따라간다.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.room) apply false
}
