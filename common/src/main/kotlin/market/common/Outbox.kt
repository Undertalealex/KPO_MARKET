package market.common

import org.slf4j.LoggerFactory
import org.springframework.amqp.core.Message
import org.springframework.amqp.core.MessageDeliveryMode
import org.springframework.amqp.core.MessageProperties
import org.springframework.amqp.rabbit.connection.CorrelationData
import org.springframework.amqp.rabbit.core.RabbitTemplate
import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID
import java.util.concurrent.TimeUnit

// сохраняем событие в транзакции с бизнес-данными
@Component
class OutboxWriter(private val jdbc: JdbcTemplate) {

    @Transactional(propagation = Propagation.MANDATORY)
    fun enqueue(messageId: UUID, aggregateId: UUID, eventType: String, routingKey: String, event: Any) {
        jdbc.update(
            """
            INSERT INTO outbox (id, aggregate_id, event_type, exchange, routing_key, payload)
            VALUES (?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            messageId, aggregateId, eventType, Messaging.EXCHANGE, routingKey, EventJson.write(event),
        )
    }
}

// после сбоя возможна повторная публикация события
@Component
class OutboxRelay(
    private val jdbc: JdbcTemplate,
    private val rabbit: RabbitTemplate,
    transactionManager: PlatformTransactionManager,
    @Value("\${market.outbox.batch-size:100}") private val batchSize: Int,
    @Value("\${market.outbox.confirm-timeout-ms:5000}") private val confirmTimeoutMs: Long,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val tx = TransactionTemplate(transactionManager)

    private data class Row(val id: UUID, val eventType: String, val exchange: String, val routingKey: String, val payload: String)

    @Scheduled(
        initialDelayString = "\${market.outbox.initial-delay-ms:2000}",
        fixedDelayString = "\${market.outbox.poll-interval-ms:500}",
    )
    fun relay() {
        try {
            while (tx.execute { publishBatch() } == batchSize) {
                // при полной выборке проверяем следующие записи
            }
        } catch (e: Exception) {
            log.warn("Ошибка отправки из outbox, повторим позже. {}", e.message)
        }
    }

    // при частичной отправке возвращаем ноль до следующего запуска
    private fun publishBatch(): Int {
        val rows = jdbc.query(
            """
            SELECT id, event_type, exchange, routing_key, payload
            FROM outbox
            WHERE published_at IS NULL
            ORDER BY created_at
            LIMIT ?
            FOR UPDATE SKIP LOCKED
            """.trimIndent(),
            { rs, _ ->
                Row(
                    id = rs.getObject("id", UUID::class.java),
                    eventType = rs.getString("event_type"),
                    exchange = rs.getString("exchange"),
                    routingKey = rs.getString("routing_key"),
                    payload = rs.getString("payload"),
                )
            },
            batchSize,
        )
        if (rows.isEmpty()) return 0

        // сначала отправляем всю группу, затем ждём подтверждений
        val pending = rows.map { row -> row to publish(row) }
        val confirmed = mutableListOf<UUID>()
        for ((row, correlation) in pending) {
            val ok = try {
                val confirm = correlation.future.get(confirmTimeoutMs, TimeUnit.MILLISECONDS)
                confirm.ack() && correlation.returned == null
            } catch (e: Exception) {
                false
            }
            if (ok) {
                confirmed += row.id
            } else {
                log.warn("Брокер не подтвердил сообщение {} ({}), повторим отправку", row.id, row.eventType)
            }
        }

        if (confirmed.isNotEmpty()) {
            jdbc.batchUpdate(
                "UPDATE outbox SET published_at = now() WHERE id = ?",
                confirmed.map { arrayOf<Any>(it) },
            )
            log.info("Опубликовано сообщений из outbox - {}", confirmed.size)
        }
        return if (confirmed.size == rows.size) rows.size else 0
    }

    private fun publish(row: Row): CorrelationData {
        val properties = MessageProperties().apply {
            messageId = row.id.toString()
            type = row.eventType
            contentType = MessageProperties.CONTENT_TYPE_JSON
            contentEncoding = "UTF-8"
            deliveryMode = MessageDeliveryMode.PERSISTENT
        }
        val correlation = CorrelationData(row.id.toString())
        rabbit.send(row.exchange, row.routingKey, Message(row.payload.toByteArray(Charsets.UTF_8), properties), correlation)
        return correlation
    }
}
