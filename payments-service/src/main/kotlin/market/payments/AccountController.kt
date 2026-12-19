package market.payments

import jakarta.validation.Valid
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Digits
import jakarta.validation.constraints.NotNull
import market.common.UserIdHeader
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal
import java.net.URI
import java.time.OffsetDateTime

data class DepositRequest(
    @field:NotNull(message = "укажите сумму")
    @field:DecimalMin(value = "0.01", message = "минимальная сумма 0.01")
    @field:Digits(integer = 17, fraction = 2, message = "допустимо до 17 цифр до запятой и до 2 после")
    val amount: BigDecimal?,
)

data class AccountResponse(
    val userId: String,
    val balance: BigDecimal,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
) {
    companion object {
        fun of(a: Account) = AccountResponse(a.userId, a.balance, a.createdAt, a.updatedAt)
    }
}

data class BalanceResponse(val userId: String, val balance: BigDecimal)

@RestController
@RequestMapping("/accounts")
class AccountController(private val service: AccountService) {

    // повторное создание счёта возвращает 409
    @PostMapping
    fun create(@RequestHeader(UserIdHeader.NAME) userId: String): ResponseEntity<AccountResponse> {
        val account = service.create(UserIdHeader.validate(userId))
        return ResponseEntity.created(URI.create("/accounts/me")).body(AccountResponse.of(account))
    }

    @GetMapping("/me")
    fun me(@RequestHeader(UserIdHeader.NAME) userId: String): AccountResponse =
        AccountResponse.of(service.get(UserIdHeader.validate(userId)))

    @PostMapping("/me/deposit")
    fun deposit(
        @RequestHeader(UserIdHeader.NAME) userId: String,
        @Valid @RequestBody request: DepositRequest,
    ): BalanceResponse = service.deposit(UserIdHeader.validate(userId), request.amount!!).let { BalanceResponse(it.userId, it.balance) }

    @GetMapping("/me/balance")
    fun balance(@RequestHeader(UserIdHeader.NAME) userId: String): BalanceResponse =
        service.get(UserIdHeader.validate(userId)).let { BalanceResponse(it.userId, it.balance) }

    // история пополнений и списаний
    @GetMapping("/me/operations")
    fun operations(@RequestHeader(UserIdHeader.NAME) userId: String): List<AccountOperation> =
        service.operations(UserIdHeader.validate(userId))
}
