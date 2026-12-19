package market.payments

import market.common.ConflictException
import market.common.NotFoundException
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.OffsetDateTime
import java.util.UUID

data class Account(
    val userId: String,
    val balance: BigDecimal,
    val version: Long,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
)

enum class OperationType { DEPOSIT, WITHDRAWAL }

data class AccountOperation(
    val id: UUID,
    val userId: String,
    val type: OperationType,
    val amount: BigDecimal,
    val balanceAfter: BigDecimal,
    val orderId: UUID?,
    val createdAt: OffsetDateTime,
)

@Repository
class AccountRepository(private val jdbc: JdbcTemplate) {

    private val mapper = RowMapper { rs, _ ->
        Account(
            userId = rs.getString("user_id"),
            balance = rs.getBigDecimal("balance"),
            version = rs.getLong("version"),
            createdAt = rs.getObject("created_at", OffsetDateTime::class.java),
            updatedAt = rs.getObject("updated_at", OffsetDateTime::class.java),
        )
    }

    // возвращаем false, если счёт уже существует
    fun createIfAbsent(userId: String): Boolean =
        jdbc.update("INSERT INTO accounts (user_id) VALUES (?) ON CONFLICT (user_id) DO NOTHING", userId) == 1

    fun find(userId: String): Account? =
        jdbc.query("SELECT * FROM accounts WHERE user_id = ?", mapper, userId).firstOrNull()

    // обновляем баланс только при совпадении версии
    fun compareAndSetBalance(userId: String, expectedVersion: Long, newBalance: BigDecimal): Boolean =
        jdbc.update(
            "UPDATE accounts SET balance = ?, version = version + 1, updated_at = now() WHERE user_id = ? AND version = ?",
            newBalance, userId, expectedVersion,
        ) == 1
}

@Repository
class OperationRepository(private val jdbc: JdbcTemplate) {

    fun insert(userId: String, type: OperationType, amount: BigDecimal, balanceAfter: BigDecimal, orderId: UUID?) {
        jdbc.update(
            "INSERT INTO account_operations (id, user_id, type, amount, balance_after, order_id) VALUES (?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(), userId, type.name, amount, balanceAfter, orderId,
        )
    }

    fun findByUser(userId: String): List<AccountOperation> =
        jdbc.query(
            "SELECT * FROM account_operations WHERE user_id = ? ORDER BY created_at DESC",
            { rs, _ ->
                AccountOperation(
                    id = rs.getObject("id", UUID::class.java),
                    userId = rs.getString("user_id"),
                    type = OperationType.valueOf(rs.getString("type")),
                    amount = rs.getBigDecimal("amount"),
                    balanceAfter = rs.getBigDecimal("balance_after"),
                    orderId = rs.getObject("order_id", UUID::class.java),
                    createdAt = rs.getObject("created_at", OffsetDateTime::class.java),
                )
            },
            userId,
        )
}

sealed interface WithdrawResult {
    data class Success(val balanceAfter: BigDecimal) : WithdrawResult
    data object AccountNotFound : WithdrawResult
    data object InsufficientFunds : WithdrawResult
}

@Service
class AccountService(
    private val accounts: AccountRepository,
    private val operations: OperationRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
    fun create(userId: String): Account {
        if (!accounts.createIfAbsent(userId)) throw ConflictException("У пользователя $userId уже есть счёт")
        log.info("Создан счёт пользователя {}", userId)
        return accounts.find(userId)!!
    }

    @Transactional(readOnly = true)
    fun get(userId: String): Account = accounts.find(userId) ?: throw NotFoundException("У пользователя $userId нет счёта")

    @Transactional(readOnly = true)
    fun operations(userId: String): List<AccountOperation> {
        get(userId)
        return operations.findByUser(userId)
    }

    @Transactional
    fun deposit(userId: String, amount: BigDecimal): Account {
        val value = amount.setScale(2, RoundingMode.UNNECESSARY)
        val updated = casLoop(userId) { it.balance + value } ?: throw NotFoundException("У пользователя $userId нет счёта")
        operations.insert(userId, OperationType.DEPOSIT, value, updated.balance, null)
        log.info("Пополнение на {} для пользователя {}. Баланс {}", value, userId, updated.balance)
        return updated
    }

    // списываем деньги в транзакции обработки заказа
    @Transactional(propagation = Propagation.MANDATORY)
    fun withdrawForOrder(userId: String, orderId: UUID, amount: BigDecimal): WithdrawResult {
        if (accounts.find(userId) == null) return WithdrawResult.AccountNotFound
        // счёт уже найден, поэтому null означает нехватку средств
        val updated = casLoop(userId) { account -> if (account.balance < amount) null else account.balance - amount }
            ?: return WithdrawResult.InsufficientFunds
        operations.insert(userId, OperationType.WITHDRAWAL, amount, updated.balance, orderId)
        return WithdrawResult.Success(updated.balance)
    }

    // при конфликте версий перечитываем баланс и повторяем расчёт
    private fun casLoop(userId: String, newBalance: (Account) -> BigDecimal?): Account? {
        repeat(MAX_CAS_ATTEMPTS) { attempt ->
            val current = accounts.find(userId) ?: return null
            val target = newBalance(current) ?: return null
            if (accounts.compareAndSetBalance(userId, current.version, target)) {
                return current.copy(balance = target, version = current.version + 1, updatedAt = OffsetDateTime.now())
            }
            log.debug("Конфликт версий счёта {}, повторяем после попытки {}", userId, attempt + 1)
        }
        throw IllegalStateException("Не удалось обновить баланс пользователя $userId из-за одновременных операций")
    }

    private companion object {
        const val MAX_CAS_ATTEMPTS = 1000
    }
}
