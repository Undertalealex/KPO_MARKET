package market.orders

import com.rabbitmq.client.Channel
import market.common.EventJson
import market.common.Messaging
import market.common.PaymentResultEvent
import org.slf4j.LoggerFactory
import org.springframework.amqp.core.Message
import org.springframework.amqp.rabbit.annotation.RabbitListener
import org.springframework.stereotype.Component
import tools.jackson.core.JacksonException

// подтверждаем доставку после фиксации статуса
@Component
class PaymentResultListener(private val orders: OrderService) {
    private val log = LoggerFactory.getLogger(javaClass)

    @RabbitListener(queues = [Messaging.PAYMENT_RESULT_QUEUE], ackMode = "MANUAL")
    fun onPaymentResult(message: Message, channel: Channel) {
        val tag = message.messageProperties.deliveryTag
        val event = try {
            EventJson.read<PaymentResultEvent>(message.body)
        } catch (e: JacksonException) {
            log.error("Некорректный результат оплаты {}, отправляем в DLQ. {}", message.messageProperties.messageId, e.message)
            channel.basicReject(tag, false)
            return
        }
        try {
            orders.applyPaymentResult(event)
            channel.basicAck(tag, false)
        } catch (e: Exception) {
            log.warn("Не удалось применить результат {}, ожидаем повторную доставку. {}", event.messageId, e.message)
            Thread.sleep(1000) // пауза перед повторной доставкой при сбое БД
            channel.basicNack(tag, false, true)
        }
    }
}
