package io.github.oatelauser.jauthhub;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.stereotype.Component;

@Component
final class RegistrationMailer {

    private final ObjectProvider<MailSender> mail;
    private final AuthServerProperties properties;
    private final String from;

    RegistrationMailer(
            ObjectProvider<MailSender> mail,
            AuthServerProperties properties,
            @Value("${JAUTH_MAIL_FROM:}") String from) {
        this.mail = mail;
        this.properties = properties;
        this.from = AccountFields.verifiedEmail(from);
    }

    boolean available() {
        return from != null && mail.getIfAvailable() != null;
    }

    boolean send(String address, String token) {
        MailSender sender = mail.getIfAvailable();
        if (from == null || sender == null) {
            return false;
        }
        var message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(address);
        message.setSubject("验证你的 JAuth Hub 邮箱");
        message.setText("请在发起注册时使用的浏览器中打开链接，并在 15 分钟内确认，完成账号创建。\n\n"
                + properties.issuer() + "/register/verify#token=" + token
                + "\n\n如果你没有申请注册，可忽略此邮件。");
        try {
            sender.send(message);
            return true;
        } catch (MailException exception) {
            // SMTP exceptions can include the original message body and verification proof.
            return false;
        }
    }
}
