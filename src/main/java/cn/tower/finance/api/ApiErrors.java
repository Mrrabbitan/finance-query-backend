package cn.tower.finance.api;

import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class ApiErrors {
    @ExceptionHandler(ApiException.class)
    ProblemDetail applicationError(ApiException exception) {
        return problem(exception.status(), exception.code(), exception.getMessage());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ProblemDetail malformedInput() {
        return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "请求格式错误或包含未声明字段。");
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    ProblemDetail missingHeader() {
        return problem(HttpStatus.BAD_REQUEST, "MISSING_REQUEST_HEADER", "缺少必需的请求头。");
    }

    private ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail result = ProblemDetail.forStatusAndDetail(status, detail);
        result.setProperty("code", code);
        result.setProperty("requestId", MDC.get(RequestIds.KEY));
        return result;
    }
}
