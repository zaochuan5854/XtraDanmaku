// 弾幕 (ニコニコ風コメント) の配置計算。Android に依存しない純 Kotlin。
// 元: https://github.com/zaochuan5854/twitch-comment-overlay の :danmaku-core
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}
