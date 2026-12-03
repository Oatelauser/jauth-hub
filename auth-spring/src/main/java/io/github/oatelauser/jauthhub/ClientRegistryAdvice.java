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

@RestControllerAdvice(
        assignableTypes = {
            DeveloperPortalController.class,
            AdminClientCatalogController.class,
            UpstreamProviderAdminController.class,
            SignupPolicyAdminController.class
        })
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

    @ExceptionHandler(UpstreamConfigurationException.class)
    ResponseEntity<SimpleResponse<Void>> provider(UpstreamConfigurationException exception) {
        var reason = exception.reason();
        var status = switch (reason) {
            case FORBIDDEN, ISSUER_NOT_ALLOWED -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
            case DISCOVERY_UNAVAILABLE, CREDENTIALS_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> HttpStatus.BAD_REQUEST;
        };
        String message = switch (reason) {
            case FORBIDDEN -> "当前账号无权管理登录提供方";
            case NOT_FOUND -> "未找到登录提供方";
            case CONFLICT -> "提供方配置已更新，请刷新后重试";
            case INVALID_INPUT -> "请检查提供方标识、客户端和密钥";
            case ISSUER_NOT_ALLOWED -> "该签发者尚未由部署方放行";
            case DISCOVERY_UNAVAILABLE -> "暂时无法验证提供方配置，当前配置保持生效";
            case DISCOVERY_INVALID -> "发现文档或端点不符合当前部署要求";
            case CREDENTIALS_UNAVAILABLE -> "凭据保护服务暂不可用，请联系部署方";
            default -> "无法保存当前提供方配置";
        };
        return problem(status, reason.name().toLowerCase(Locale.ROOT), message);
    }

    @ExceptionHandler(UpstreamProviderAdminController.ReadOnlyProviderException.class)
    ResponseEntity<SimpleResponse<Void>> readOnlyProvider() {
        return problem(HttpStatus.CONFLICT, "config_readonly", "此提供方由部署方配置");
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
