package market.orders

import market.common.Messaging
import market.common.NotFoundException
import market.common.OutboxWriter
import market.common.PaymentRequestedEvent
import market.common.PaymentResultEvent
import market.common.PaymentStatus
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

enum class OrderStatus {
    // ожидает оплаты
    NEW,

    // оплата прошла
    FINISHED,

    // оплата не прошла
    CANCELLED,
}

data class Order(
    val id: UUID,
    val userId: String,
    val amount: BigDecimal,
    val description: String,
    val status: OrderStatus,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
)

@Repository
class OrderRepository(private val jdbc: JdbcTemplate) {

    private val mapper = RowMapper { rs, _ ->
        Order(
            id = rs.getObject("id", UUID::class.java),
            userId = rs.getString("user_id"),
            amount = rs.getBigDecimal("amount"),
            description = rs.getString("description"),
            status = OrderStatus.valueOf(rs.getString("status")),
            createdAt = rs.getObject("created_at", OffsetDateTime::class.java),
            updatedAt = rs.getObject("updated_at", OffsetDateTime::class.java),
        )
    }

    fun insert(order: Order) {
        jdbc.update(
            "INSERT INTO orders (id, user_id, amount, description, status, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
            order.id, order.userId, order.amount, order.description, order.status.name, order.createdAt, order.updatedAt,
        )
    }

    fun findByUser(userId: String): List<Order> =
        jdbc.query("SELECT * FROM orders WHERE user_id = ? ORDER BY created_at DESC", mapper, userId)

    fun findByIdAndUser(id: UUID, userId: String): Order? =
        jdbc.query("SELECT * FROM orders WHERE id = ? AND user_id = ?", mapper, id, userId).firstOrNull()

    fun findById(id: UUID): Order? =
        jdbc.query("SELECT * FROM orders WHERE id = ?", mapper, id).firstOrNull()

    // меняем статус только у нового заказа
    fun completeIfNew(id: UUID, status: OrderStatus): Boolean =
        jdbc.update(
            "UPDATE orders SET status = ?, updated_at = now() WHERE id = ? AND status = 'NEW'",
            status.name, id,
        ) == 1
}

@Service
class OrderService(
    private val orders: OrderRepository,
    private val outbox: OutboxWriter,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // сохраняем заказ и запрос на оплату в одной транзакции
    @Transactional
    fun create(userId: String, amount: BigDecimal, description: String): Order {
        val now = OffsetDateTime.now()
        val order = Order(
            id = UUID.randomUUID(),
            userId = userId,
            amount = amount.setScale(2, RoundingMode.UNNECESSARY),
            description = description,
            status = OrderStatus.NEW,
            createdAt = now,
            updatedAt = now,
        )
        orders.insert(order)

        val messageId = UUID.randomUUID()
        val event = PaymentRequestedEvent(messageId, order.id, userId, order.amount, Instant.now())
        outbox.enqueue(messageId, order.id, PaymentRequestedEvent.TYPE, Messaging.PAYMENT_REQUESTED_ROUTING_KEY, event)
        log.info("Создан заказ {} пользователя {} на сумму {}, запрошена оплата", order.id, userId, order.amount)
        return order
    }

    @Transactional(readOnly = true)
    fun list(userId: String): List<Order> = orders.findByUser(userId)

    @Transactional(readOnly = true)
    fun get(userId: String, orderId: UUID): Order =
        orders.findByIdAndUser(orderId, userId) ?: throw NotFoundException("Заказ $orderId не найден")

    // повторный результат не меняет статус
    @Transactional
    fun applyPaymentResult(event: PaymentResultEvent) {
        val target = when (event.status) {
            PaymentStatus.SUCCESS -> OrderStatus.FINISHED
            PaymentStatus.FAILED -> OrderStatus.CANCELLED
        }
        if (orders.completeIfNew(event.orderId, target)) {
            log.info("Заказ {} получил статус {} (причина отказа - {})", event.orderId, target, event.reason ?: "-")
            return
        }
        val current = orders.findById(event.orderId)
        if (current == null) {
            log.warn("Пропущен результат {} для неизвестного заказа {}", event.messageId, event.orderId)
        } else {
            log.info("Повторный результат {} для заказа {} со статусом {} пропущен", event.messageId, event.orderId, current.status)
        }
    }
}
