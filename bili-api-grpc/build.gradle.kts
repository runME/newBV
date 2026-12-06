
import com.google.protobuf.gradle.proto

plugins {
    alias(libs.plugins.google.protobuf)
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(libs.grpc.kotlin.stub)
    api(libs.grpc.okhttp)
    api(libs.grpc.protobuf)
    api(libs.grpc.stub)
    api(libs.protobuf.kotlin)
    implementation(libs.kotlinx.coroutines)

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.truth)
}

sourceSets["main"].proto {
    srcDir("./proto")
    ProtobufConfiguration.excludeProtoFiles.forEach(::exclude)
}

// 代码生成插件与运行时必须同版本：生成的桩代码会引用同版本运行时才有的 API
// （如 1.75 起的 ClientCalls.blockingV2UnaryCall）。版本下限见 libs.versions.toml 的 grpc 说明。
val grpcVersion = libs.versions.grpc.asProvider()

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:3.25.5"
    }
    plugins {
        create("java") {
            artifact = "io.grpc:protoc-gen-grpc-java:${grpcVersion.get()}"
        }
        create("grpc") {
            artifact = "io.grpc:protoc-gen-grpc-java:${grpcVersion.get()}"
        }
        create("grpckt") {
            artifact = "io.grpc:protoc-gen-grpc-kotlin:1.4.1:jdk8@jar"
        }
    }
    generateProtoTasks {
        all().forEach {
            it.builtins {
                named("java") {
                }
                create("kotlin") {
                }
            }
            it.plugins {
                create("grpc") {
                }
                create("grpckt") {
                }
            }
        }
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
}
