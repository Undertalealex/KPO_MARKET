package market.payments

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.scheduling.annotation.EnableScheduling

@SpringBootApplication(scanBasePackages = ["market.payments", "market.common"])
@EnableScheduling
class PaymentsServiceApplication

fun main(args: Array<String>) {
    runApplication<PaymentsServiceApplication>(*args)
}
