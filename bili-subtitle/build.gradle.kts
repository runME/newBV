plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    implementation(libs.kotlinx.serialization)

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.truth)
    // 属性测试 / fuzz：只用 Arb + forAll，跑在 JUnit 5 上（docs/agents/testing.md §5.6）
    testImplementation(libs.kotest.property)
    // Kotest 6 的 forAll 是 suspend 函数，用 runTest 包起来
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.withType<Test> {
    useJUnitPlatform()
}
