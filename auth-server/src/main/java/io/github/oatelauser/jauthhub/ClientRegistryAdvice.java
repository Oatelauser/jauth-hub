package io.github.oatelauser.jauthhub;

import io.github.oatelauser.springplus.web.response.SimpleResponse;
import java.util.Locale;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = {DeveloperPortalController.class, AdminClientCatalogController.class})
final class ClientRegistryAdvice {

    @ExceptionHandler(ClientRegistryException.class)
    ResponseEntity<SimpleResponse<Void>> registry(ClientRegistryException exception) {
        var reason = exception.reason();
        var status = switch (reason) {
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT, ROTATION_IN_PROGRESS, QUOTA_EXCEEDED, SECRET_UNAVAILABLE -> HttpStatus.CONFLICT;
            default -> HttpStatus.BAD_REQUEST;
        };
        String message = switch (reason) {
            case FORBIDDEN -> "当前账号无权执行此操作";
            case NOT_FOUND -> "未找到可管理的记录";
            case INVALID_NAME -> "请输入有效的应用或目录名称";
            case INVALID_REDIRECTS -> "请填写完整且已允许的回调地址";
            case INVALID_SCOPE, INVALID_SCOPES -> "请选择当前目标 API 允许的权限";
            case INVALID_RESOURCE -> "请选择已登记的目标 API";
            case CONFLICT -> "该记录已存在或状态已发生变化";
            case QUOTA_EXCEEDED -> "应用数量已达到本系统的配额";
            case SECRET_UNAVAILABLE -> "该应用当前没有可操作的密钥";
            case ROTATION_IN_PROGRESS -> "当前仍有旧密钥处于轮转有效期内";
            default -> "无法保存当前配置";
        };
        return problem(status, reason.name().toLowerCase(Locale.ROOT), message);
    }

    @ExceptionHandler({
        MethodArgumentNotValidException.class,
        HttpMessageNotReadableException.class,
        IllegalArgumentException.class
    })
    ResponseEntity<SimpleResponse<Void>> invalidInput() {
        return problem(HttpStatus.BAD_REQUEST, "invalid_input", "请检查请求中的必填字段和格式");
    }

    @ExceptionHandler(FreshAuthentication.RequiredException.class)
    ResponseEntity<SimpleResponse<Void>> freshAuthentication() {
        return problem(HttpStatus.FORBIDDEN, "reauth_required", "请重新登录后执行此安全操作");
    }

    private static ResponseEntity<SimpleResponse<Void>> problem(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(SimpleResponse.fail(code, message));
    }
}
