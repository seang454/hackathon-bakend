package rupp.co.weather.features.auth.service;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;
import rupp.co.weather.features.notification.config.MailNotificationProperties;

/** Sends one-time codes. The code is never written to a log. */
@Component
@RequiredArgsConstructor
public class AccountMailer {

    private final ObjectProvider<JavaMailSender> sender;
    private final MailNotificationProperties properties;

    public boolean isAvailable() {
        return properties.isEnabled() && sender.getIfAvailable() != null;
    }

    public void sendCode(String to, String code, boolean reset, boolean en) {
        SimpleMailMessage mail = new SimpleMailMessage();
        mail.setFrom(properties.getFromAddress());
        mail.setTo(to);
        if (en) {
            mail.setSubject(reset ? "Your password reset code" : "Confirm your email");
            mail.setText((reset ? "Use this code to choose a new password: " : "Use this code to confirm your email: ") + code
                    + "\n\nThe code works for 15 minutes. Never share it with anyone."
                    + "\nIf you did not ask for this, you can ignore this email.");
        } else {
            mail.setSubject(reset ? "លេខកូដប្តូរពាក្យសម្ងាត់" : "បញ្ជាក់អ៊ីមែលរបស់អ្នក");
            mail.setText((reset ? "ប្រើលេខកូដនេះដើម្បីកំណត់ពាក្យសម្ងាត់ថ្មី៖ " : "ប្រើលេខកូដនេះដើម្បីបញ្ជាក់អ៊ីមែលរបស់អ្នក៖ ") + code
                    + "\n\nលេខកូដនេះប្រើបាន ១៥ នាទី។ កុំប្រាប់លេខកូដនេះទៅអ្នកណា។"
                    + "\nបើអ្នកមិនបានស្នើសុំទេ សូមកុំខ្វល់នឹងអ៊ីមែលនេះ។");
        }
        sender.getObject().send(mail);
    }
}
