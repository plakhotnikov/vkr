package ru.vkr.rca.app.api;

import java.util.List;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.exc.MismatchedInputException;

import ru.vkr.rca.app.api.generated.model.ErrorDetail;
import ru.vkr.rca.app.api.generated.model.ErrorResponse;
import ru.vkr.rca.app.application.error.ErrorCode;
import ru.vkr.rca.app.application.error.NotFoundException;
import ru.vkr.rca.app.application.error.RejectedRequestException;
import ru.vkr.rca.app.application.error.TelemetryUnavailableException;

/** Любая ошибка — {@link ErrorResponse}: код, безопасное сообщение, детали. Стек и ответы внешних систем — только в журнале. */
@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);
    private static final String VALIDATION_MESSAGE = "запрос не прошёл проверку";

    @ExceptionHandler
    ResponseEntity<Object> rejected(RejectedRequestException e) {
        return response(HttpStatus.BAD_REQUEST, e.code(), e.getMessage(),
                e.field() == null ? List.of() : List.of(new ErrorDetail(e.field(), e.getMessage())));
    }

    @ExceptionHandler
    ResponseEntity<Object> notFound(NotFoundException e) {
        return response(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, e.getMessage(), List.of());
    }

    @ExceptionHandler
    ResponseEntity<Object> telemetryUnavailable(TelemetryUnavailableException e) {
        log.warn("сервер телеметрии недоступен", e);
        return response(HttpStatus.BAD_GATEWAY, ErrorCode.TELEMETRY_UNAVAILABLE, e.getMessage(), List.of());
    }

    @ExceptionHandler
    ResponseEntity<Object> unsuitableType(MethodArgumentTypeMismatchException e) {
        return response(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED, VALIDATION_MESSAGE,
                List.of(new ErrorDetail(e.getName(), "недопустимое значение")));
    }

    @ExceptionHandler
    ResponseEntity<Object> unexpected(Exception e) {
        log.error("непредвиденная ошибка запроса", e);
        return response(HttpStatus.INTERNAL_SERVER_ERROR, ErrorCode.INTERNAL_ERROR, "внутренняя ошибка", List.of());
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException e, HttpHeaders headers, HttpStatusCode status,
            WebRequest request) {
        return response(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED, VALIDATION_MESSAGE, e.getBindingResult().getAllErrors().stream()
                .map(error -> new ErrorDetail(error instanceof FieldError field ? field.getField() : error.getObjectName(),
                        error.getDefaultMessage()))
                .toList());
    }

    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(HandlerMethodValidationException e, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        if (e.isForReturnValue()) {
            log.error("ответ не соответствует контракту: {}", e.getParameterValidationResults());
            return response(HttpStatus.INTERNAL_SERVER_ERROR, ErrorCode.INTERNAL_ERROR, "внутренняя ошибка", List.of());
        }
        return response(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED, VALIDATION_MESSAGE, e.getParameterValidationResults().stream()
                .flatMap(result -> result.getResolvableErrors().stream().map(error -> new ErrorDetail(
                        error instanceof FieldError field ? field.getField() : result.getMethodParameter().getParameterName(),
                        error.getDefaultMessage())))
                .toList());
    }

    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException e, HttpHeaders headers, HttpStatusCode status,
            WebRequest request) {
        List<ErrorDetail> details = e.getCause() instanceof MismatchedInputException wrong && !wrong.getPath().isEmpty()
                ? List.of(new ErrorDetail(path(wrong), "недопустимое значение")) : List.of();
        return response(HttpStatus.BAD_REQUEST, ErrorCode.MALFORMED_REQUEST, "тело запроса не разобрать", details);
    }

    /** Прочие ошибки MVC: нет такого адреса, метода или типа содержимого. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception e, Object body, HttpHeaders headers, HttpStatusCode status,
            WebRequest request) {
        if (status.is5xxServerError()) {
            log.error("ошибка обработки запроса", e);
            return response(status, ErrorCode.INTERNAL_ERROR, "внутренняя ошибка", List.of());
        }
        ErrorCode code = status.isSameCodeAs(HttpStatus.NOT_FOUND) ? ErrorCode.NOT_FOUND : ErrorCode.REQUEST_FAILED;
        HttpStatus known = HttpStatus.resolve(status.value());
        ErrorResponse error = new ErrorResponse(code.code(), known == null ? "запрос отклонён" : known.getReasonPhrase(), List.of());
        return new ResponseEntity<>(error, headers, status);
    }

    /** Путь до поля: alerts[0].startsAt. */
    private static String path(JacksonException e) {
        return e.getPath().stream().map(step -> step.getPropertyName() == null ? "[" + step.getIndex() + "]" : step.getPropertyName())
                .collect(Collectors.joining(".")).replace(".[", "[");
    }

    private static ResponseEntity<Object> response(HttpStatusCode status, ErrorCode code, String message, List<ErrorDetail> details) {
        return ResponseEntity.status(status).body(new ErrorResponse(code.code(), message, details));
    }
}
