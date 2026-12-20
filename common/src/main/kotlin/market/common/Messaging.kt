package market.common

import org.springframework.amqp.core.BindingBuilder
import org.springframework.amqp.core.Declarable
import org.springframework.amqp.core.Declarables
import org.springframework.amqp.core.DirectExchange
import org.springframework.amqp.core.ExchangeBuilder
import org.springframework.amqp.core.Queue
import org.springframework.amqp.core.QueueBuilder
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

object Messaging {
    // основной обменник событий
    const val EXCHANGE = "market.events"

    // обменник для сообщений, которые не удалось обработать
    const val DEAD_LETTER_EXCHANGE = "market.events.dlx"

    const val PAYMENT_REQUESTED_ROUTING_KEY = "payment.requested"
    const val PAYMENT_RESULT_ROUTING_KEY = "payment.result"

    // очередь сервиса платежей
    const val PAYMENT_REQUESTED_QUEUE = "payments.payment-requested"

    // очередь сервиса заказов
    const val PAYMENT_RESULT_QUEUE = "orders.payment-result"

    const val DELIVERY_LIMIT = 10

    fun deadLetterQueue(queue: String) = "$queue.dlq"
}

// оба сервиса объявляют очереди и привязки независимо от порядка запуска
@Configuration(proxyBeanMethods = false)
class MessagingTopology {

    @Bean
    fun marketTopology(): Declarables {
        val exchange = ExchangeBuilder.directExchange(Messaging.EXCHANGE).durable(true).build<DirectExchange>()
        val dlx = ExchangeBuilder.directExchange(Messaging.DEAD_LETTER_EXCHANGE).durable(true).build<DirectExchange>()

        val declarables = mutableListOf<Declarable>(exchange, dlx)
        listOf(
            Messaging.PAYMENT_REQUESTED_QUEUE to Messaging.PAYMENT_REQUESTED_ROUTING_KEY,
            Messaging.PAYMENT_RESULT_QUEUE to Messaging.PAYMENT_RESULT_ROUTING_KEY,
        ).forEach { (queueName, routingKey) ->
            val dlqName = Messaging.deadLetterQueue(queueName)
            val queue: Queue = QueueBuilder.durable(queueName)
                .quorum()
                .deliveryLimit(Messaging.DELIVERY_LIMIT)
                .deadLetterExchange(Messaging.DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(dlqName)
                .build()
            val dlq: Queue = QueueBuilder.durable(dlqName).quorum().build()
            declarables += queue
            declarables += dlq
            declarables += BindingBuilder.bind(queue).to(exchange).with(routingKey)
            declarables += BindingBuilder.bind(dlq).to(dlx).with(dlqName)
        }
        return Declarables(declarables)
    }
}

// настройки JSON для сообщений независимы от HTTP
object EventJson {
    val mapper: JsonMapper = JsonMapper.builder()
        .addModule(KotlinModule.Builder().build())
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build()

    fun write(value: Any): String = mapper.writeValueAsString(value)

    inline fun <reified T> read(bytes: ByteArray): T = mapper.readValue(bytes, T::class.java)
}
