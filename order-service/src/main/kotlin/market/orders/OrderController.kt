package market.orders

import jakarta.validation.Valid
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Digits
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import market.common.UserIdHeader
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal
import java.net.URI
import java.time.OffsetDateTime
import java.util.UUID

data class CreateOrderRequest(
    @field:NotNull(message = "укажите сумму")
    @field:DecimalMin(value = "0.01", message = "минимальная сумма 0.01")
    @field:Digits(integer = 17, fraction = 2, message = "допустимо до 17 цифр до запятой и до 2 после")
    val amount: BigDecimal?,

    @field:Size(max = 1000, message = "допустимо до 1000 символов")
    val description: String? = null,
)

data class OrderResponse(
    val id: UUID,
    val userId: String,
    val amount: BigDecimal,
    val description: String,
    val status: OrderStatus,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
) {
    companion object {
        fun of(o: Order) = OrderResponse(o.id, o.userId, o.amount, o.description, o.status, o.createdAt, o.updatedAt)
    }
}

data class OrderStatusResponse(val id: UUID, val status: OrderStatus)

@RestController
@RequestMapping("/orders")
class OrderController(private val service: OrderService) {

    // создаём заказ и запускаем оплату в фоне
    @PostMapping
    fun create(
        @RequestHeader(UserIdHeader.NAME) userId: String,
        @Valid @RequestBody request: CreateOrderRequest,
    ): ResponseEntity<OrderResponse> {
        val order = service.create(UserIdHeader.validate(userId), request.amount!!, request.description?.trim().orEmpty())
        return ResponseEntity.created(URI.create("/orders/${order.id}")).body(OrderResponse.of(order))
    }

    @GetMapping
    fun list(@RequestHeader(UserIdHeader.NAME) userId: String): List<OrderResponse> =
        service.list(UserIdHeader.validate(userId)).map(OrderResponse::of)

    @GetMapping("/{orderId}")
    fun get(
        @RequestHeader(UserIdHeader.NAME) userId: String,
        @PathVariable orderId: UUID,
    ): OrderResponse = OrderResponse.of(service.get(UserIdHeader.validate(userId), orderId))

    @GetMapping("/{orderId}/status")
    fun status(
        @RequestHeader(UserIdHeader.NAME) userId: String,
        @PathVariable orderId: UUID,
    ): OrderStatusResponse = service.get(UserIdHeader.validate(userId), orderId).let { OrderStatusResponse(it.id, it.status) }
}
