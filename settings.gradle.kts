plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "market"

// контракты событий, очереди, отправка из outbox и обработка ошибок HTTP
include(":common")
// сервис заказов с исходящей очередью
include(":order-service")
// платежи с inbox, outbox и проверкой версии баланса
include(":payments-service")
