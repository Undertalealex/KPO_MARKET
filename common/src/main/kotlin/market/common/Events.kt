package market.common

import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

// контракты сообщений между сервисами

// запрос на оплату заказа
data class PaymentRequestedEvent(
    val messageId: UUID,
    val orderId: UUID,
    val userId: String,
    val amount: BigDecimal,
    val occurredAt: Instant,
) {
    companion object {
        const val TYPE = "PaymentRequested"
    }
}

enum class PaymentStatus { SUCCESS, FAILED }

// результат оплаты заказа
data class PaymentResultEvent(
    val messageId: UUID,
    val orderId: UUID,
    val userId: String,
    val amount: BigDecimal,
    val status: PaymentStatus,
    // код отказа или null при успехе
    val reason: String?,
    val occurredAt: Instant,
) {
    companion object {
        const val TYPE = "PaymentResult"
    }
}
