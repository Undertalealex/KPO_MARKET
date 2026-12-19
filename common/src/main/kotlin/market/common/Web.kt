package market.common

import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.HttpRequestMethodNotSupportedException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.MissingRequestHeaderException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.HandlerMethodValidationException
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.servlet.resource.NoResourceFoundException

// заголовок с идентификатором пользователя
object UserIdHeader {
    const val NAME = "X-User-Id"
    private const val MAX_LENGTH = 64
    private val ALLOWED = Regex("^[A-Za-z0-9._:@-]+$")

    fun validate(raw: String): String {
        val userId = raw.trim()
        if (userId.isEmpty() || userId.length > MAX_LENGTH || !ALLOWED.matches(userId)) {
            throw BadRequestException(
                "Заголовок $NAME должен содержать от 1 до $MAX_LENGTH символов из набора [A-Za-z0-9._:@-]",
            )
        }
        return userId
    }
}

open class ApiException(val status: HttpStatus, message: String) : RuntimeException(message)
class BadRequestException(message: String) : ApiException(HttpStatus.BAD_REQUEST, message)
class NotFoundException(message: String) : ApiException(HttpStatus.NOT_FOUND, message)
class ConflictException(message: String) : ApiException(HttpStatus.CONFLICT, message)

// переводим ошибки в формат RFC 9457
@RestControllerAdvice
class ApiExceptionHandler {
    private val log = LoggerFactory.getLogger(javaClass)

    @ExceptionHandler(ApiException::class)
    fun api(e: ApiException) = problem(e.status, e.message ?: "Ошибка запроса")

    @ExceptionHandler(MissingRequestHeaderException::class)
    fun missingHeader(e: MissingRequestHeaderException) =
        problem(HttpStatus.BAD_REQUEST, "Отсутствует обязательный заголовок ${e.headerName}")

    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun invalidBody(e: MethodArgumentNotValidException) = problem(
        HttpStatus.BAD_REQUEST,
        e.bindingResult.fieldErrors.joinToString("; ") { "${it.field}: ${it.defaultMessage}" }.ifEmpty { "Некорректный запрос" },
    )

    @ExceptionHandler(HandlerMethodValidationException::class)
    fun invalidArgs(e: HandlerMethodValidationException) = problem(
        HttpStatus.BAD_REQUEST,
        e.allErrors.joinToString("; ") { it.defaultMessage ?: "некорректное значение" },
    )

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun unreadable(e: HttpMessageNotReadableException) = problem(HttpStatus.BAD_REQUEST, "Некорректный JSON в теле запроса")

    @ExceptionHandler(MethodArgumentTypeMismatchException::class)
    fun typeMismatch(e: MethodArgumentTypeMismatchException) =
        problem(HttpStatus.BAD_REQUEST, "Некорректное значение параметра ${e.name}")

    @ExceptionHandler(HttpRequestMethodNotSupportedException::class)
    fun method(e: HttpRequestMethodNotSupportedException) = problem(HttpStatus.METHOD_NOT_ALLOWED, "Метод не поддерживается")

    @ExceptionHandler(NoResourceFoundException::class)
    fun noResource(e: NoResourceFoundException) = problem(HttpStatus.NOT_FOUND, "Ресурс не найден")

    @ExceptionHandler(Exception::class)
    fun unexpected(e: Exception): ProblemDetail {
        log.error("Непредвиденная ошибка", e)
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "Внутренняя ошибка сервера")
    }

    private fun problem(status: HttpStatus, detail: String): ProblemDetail =
        ProblemDetail.forStatusAndDetail(status, detail).apply {
            title = when (status.value()) {
                400 -> "Некорректный запрос"
                404 -> "Ресурс не найден"
                405 -> "Метод не поддерживается"
                409 -> "Конфликт данных"
                else -> "Внутренняя ошибка сервера"
            }
        }
}
