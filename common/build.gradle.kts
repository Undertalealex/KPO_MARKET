import org.springframework.boot.gradle.plugin.SpringBootPlugin

// общая библиотека для обоих сервисов без отдельного исполняемого архива
plugins {
    `java-library`
}

dependencies {
    api(platform(SpringBootPlugin.BOM_COORDINATES))

    api("org.springframework.boot:spring-boot-starter-webmvc")
    api("org.springframework.boot:spring-boot-starter-validation")
    api("org.springframework.boot:spring-boot-starter-jdbc")
    api("org.springframework.boot:spring-boot-starter-amqp")
    api("tools.jackson.module:jackson-module-kotlin")
    api("org.jetbrains.kotlin:kotlin-reflect")
}
