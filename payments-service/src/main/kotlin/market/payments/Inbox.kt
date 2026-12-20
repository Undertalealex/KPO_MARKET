package market.payments

import com.rabbitmq.client.Channel
import market.common.EventJson
import market.common.Messaging
import market.common.OutboxWriter
import market.common.PaymentRequestedEvent
import market.common.PaymentResultEvent
import market.common.PaymentStatus
import org.slf4j.LoggerFactory
import org.springframework.amqp.core.Message
import org.springframework.amqp.rabbit.annotation.RabbitListener
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.core.JacksonException
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

data class InboxMessage(val messageId: UUID, val eventType: String, val payload: String)

@Repository
class InboxRepository(private val jdbc: JdbcTemplate) {

    // пропускаем повторное сообщение
    fun saveIfAbsent(messageId: UUID, eventType: String, payload: String): Boolean =
        jdbc.update(
            "INSERT INTO inbox (message_id, event_type, payload) VALUES (?, ?, ?) ON CONFLICT (message_id) DO NOTHING",
            messageId, eventType, payload,
        ) == 1

    // блокируем старейшую доступную запись, пропуская занятые строки
    fun lockNextUnprocessed(): InboxMessage? =
        jdbc.query(
            """
            SELECT message_id, event_type, payload FROM inbox
            WHERE processed_at IS NULL AND (retry_after IS NULL OR retry_after <= now())
            ORDER BY received_at
            LIMIT 1
            FOR UPDATE SKIP LOCKED
            """.trimIndent(),
            { rs, _ -> InboxMessage(rs.getObject("message_id", UUID::class.java), rs.getString("event_type"), rs.getString("payload")) },
        ).firstOrNull()

    fun defer(messageId: UUID) {
        jdbc.update(
            "UPDATE inbox SET retry_after = now() + interval '30 seconds' WHERE message_id = ? AND processed_at IS NULL",
            messageId,
        )
    }

    fun markProcessed(messageId: UUID) {
        jdbc.update("UPDATE inbox SET processed_at = now() WHERE message_id = ?", messageId)
    }
}

@Repository
class PaymentRepository(private val jdbc: JdbcTemplate) {
    fun exists(orderId: UUID): Boolean =
        jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM payments WHERE order_id = ?)", Boolean::class.java, orderId) == true

    fun insert(orderId: UUID, userId: String, amount: BigDecimal, status: PaymentStatus, reason: String?) {
        jdbc.update(
            "INSERT INTO payments (order_id, user_id, amount, status, reason) VALUES (?, ?, ?, ?, ?)",
            orderId, userId, amount, status.name, reason,
        )
    }
}

// сохраняем запрос в inbox до подтверждения доставки
@Component
class PaymentRequestListener(private val inbox: InboxRepository) {
    private val log = LoggerFactory.getLogger(javaClass)

    @RabbitListener(queues = [Messaging.PAYMENT_REQUESTED_QUEUE], ackMode = "MANUAL")
    fun onPaymentRequested(message: Message, channel: Channel) {
        val tag = message.messageProperties.deliveryTag
        val payload = String(message.body, Charsets.UTF_8)
        val event = try {
            EventJson.read<PaymentRequestedEvent>(message.body)
        } catch (e: JacksonException) {
            log.error("Некорректный запрос оплаты {}, отправляем в DLQ. {}", message.messageProperties.messageId, e.message)
            channel.basicReject(tag, false)
            return
        }
        try {
            // одна команда INSERT с ON CONFLICT атомарна
            if (inbox.saveIfAbsent(event.messageId, PaymentRequestedEvent.TYPE, payload)) {
                log.info("Получен запрос оплаты {} для заказа {}", event.messageId, event.orderId)
            } else {
                log.info("Пропущен дубликат сообщения {} для заказа {}", event.messageId, event.orderId)
            }
            channel.basicAck(tag, false)
        } catch (e: Exception) {
            log.warn("Не удалось сохранить сообщение {} в inbox, ожидаем повторную доставку. {}", event.messageId, e.message)
            Thread.sleep(1000)
            channel.basicNack(tag, false, true)
        }
    }
}

// фиксируем списание и результат в одной транзакции
@Component
class PaymentProcessor(
    private val inbox: InboxRepository,
    private val payments: PaymentRepository,
    private val accounts: AccountService,
    private val outbox: OutboxWriter,
    transactionManager: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val tx = TransactionTemplate(transactionManager)

    @Scheduled(initialDelayString = "\${market.inbox.initial-delay-ms:2000}", fixedDelayString = "\${market.inbox.poll-interval-ms:500}")
    fun processInbox() {
        try {
            repeat(100) {
                var selected: UUID? = null
                try {
                    tx.executeWithoutResult {
                        val message = inbox.lockNextUnprocessed() ?: return@executeWithoutResult
                        selected = message.messageId
                        process(message)
                    }
                    if (selected == null) return
                } catch (e: Exception) {
                    val id = selected ?: throw e
                    // откладываем запись после отката, чтобы обработать другие заказы
                    log.warn("Ошибка обработки сообщения {}, повтор через 30 секунд", id, e)
                    inbox.defer(id)
                }
            }
        } catch (e: Exception) {
            log.warn("Ошибка обработки inbox, повторим позже. {}", e.message)
        }
    }

    // обрабатываем заблокированную запись
    private fun process(message: InboxMessage) {
        val event = EventJson.mapper.readValue(message.payload, PaymentRequestedEvent::class.java)

        if (payments.exists(event.orderId)) {
            // результат уже сохранён в outbox
            log.info("Заказ {} уже обработан, сообщение {} пропущено", event.orderId, message.messageId)
        } else {
            val (status, reason) = charge(event)
            payments.insert(event.orderId, event.userId, event.amount, status, reason)

            val resultId = UUID.randomUUID()
            val result = PaymentResultEvent(resultId, event.orderId, event.userId, event.amount, status, reason, Instant.now())
            outbox.enqueue(resultId, event.orderId, PaymentResultEvent.TYPE, Messaging.PAYMENT_RESULT_ROUTING_KEY, result)
            log.info("Оплата заказа {} пользователя {}. Результат {}{}", event.orderId, event.userId, status, reason?.let { " ($it)" } ?: "")
        }
        inbox.markProcessed(message.messageId)
    }

    private fun charge(event: PaymentRequestedEvent): Pair<PaymentStatus, String?> {
        if (event.amount.signum() <= 0) return PaymentStatus.FAILED to "INVALID_AMOUNT"
        return when (accounts.withdrawForOrder(event.userId, event.orderId, event.amount)) {
            is WithdrawResult.Success -> PaymentStatus.SUCCESS to null
            WithdrawResult.AccountNotFound -> PaymentStatus.FAILED to "ACCOUNT_NOT_FOUND"
            WithdrawResult.InsufficientFunds -> PaymentStatus.FAILED to "INSUFFICIENT_FUNDS"
        }
    }
}
