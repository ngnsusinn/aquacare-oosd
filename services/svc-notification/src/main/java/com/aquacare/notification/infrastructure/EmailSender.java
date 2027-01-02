package com.aquacare.notification.infrastructure;

import com.aquacare.notification.domain.AlertRecord;
import com.aquacare.notification.domain.DeliveryResult;
import com.aquacare.notification.domain.NotificationRecipient;
import com.aquacare.notification.domain.NotificationSender;
import com.aquacare.notification.domain.NotifyChannel;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Properties;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Component;

/** Sends alert emails via SMTP with bounded socket timeouts and safe error reporting. */
@Component
public class EmailSender implements NotificationSender {

  private static final ZoneId VIETNAM_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
  private static final DateTimeFormatter TIME_FMT =
      DateTimeFormatter.ofPattern("HH:mm:ss dd/MM/yyyy").withZone(VIETNAM_ZONE);

  private final NotificationProperties.Smtp smtpConfig;
  private final JavaMailSenderImpl mailSender;

  public EmailSender(NotificationProperties properties) {
    this.smtpConfig = properties.smtp();
    this.mailSender = smtpConfig.configured() ? buildMailSender(smtpConfig) : null;
  }

  @Override
  public NotifyChannel channel() {
    return NotifyChannel.EMAIL;
  }

  @Override
  public DeliveryResult send(NotificationRecipient recipient, AlertRecord alert) {
    if (mailSender == null) {
      return DeliveryResult.failed("SMTP_NOT_CONFIGURED", "Chưa cấu hình máy chủ SMTP.");
    }
    if (recipient.email() == null || recipient.email().isBlank()) {
      return DeliveryResult.failed(
          "MISSING_RECIPIENT_EMAIL", "Chưa có bản sao email của chủ ao.");
    }
    SimpleMailMessage mail = new SimpleMailMessage();
    mail.setFrom(smtpConfig.from());
    mail.setTo(recipient.email());
    mail.setSubject(buildSubject(alert));
    mail.setText(buildBody(recipient, alert));
    try {
      mailSender.send(mail);
      return DeliveryResult.sent();
    } catch (MailException ex) {
      return DeliveryResult.failed("SMTP_SEND_FAILED", safeMessage(ex));
    }
  }

  private static String buildSubject(AlertRecord alert) {
    String prefix;
    switch (alert.severity()) {
      case CRITICAL -> prefix = "[AquaCare][NGUY HIỂM]";
      case WARNING -> prefix = "[AquaCare][CẢNH BÁO]";
      default -> prefix = "[AquaCare][THÔNG TIN]";
    }
    String pond = alert.pondName() == null ? alert.pondId().toString() : alert.pondName();
    return prefix + " Ao " + pond;
  }

  private static String buildBody(NotificationRecipient recipient, AlertRecord alert) {
    String greeting =
        recipient.fullName() == null || recipient.fullName().isBlank()
            ? "Xin chào,"
            : "Xin chào " + recipient.fullName() + ",";
    return greeting
        + "\n\n"
        + alert.message()
        + "\nThời điểm sự cố: "
        + TIME_FMT.format(alert.eventOccurredAt())
        + " (GMT+7)"
        + "\nMã cảnh báo: "
        + alert.id()
        + "\n\nVui lòng kiểm tra trang AquaCare để xem chi tiết.";
  }

  private static String safeMessage(MailException ex) {
    String msg = ex.getMessage();
    if (msg == null || msg.isBlank()) {
      return ex.getClass().getSimpleName();
    }
    return msg.length() <= 240 ? msg : msg.substring(0, 240);
  }

  private static JavaMailSenderImpl buildMailSender(NotificationProperties.Smtp cfg) {
    JavaMailSenderImpl sender = new JavaMailSenderImpl();
    sender.setHost(cfg.host());
    sender.setPort(cfg.port());
    if (cfg.auth() && !cfg.username().isEmpty()) {
      sender.setUsername(cfg.username());
      sender.setPassword(cfg.password());
    }
    Properties props = sender.getJavaMailProperties();
    props.put("mail.transport.protocol", "smtp");
    props.put("mail.smtp.auth", Boolean.toString(cfg.auth() && !cfg.username().isEmpty()));
    props.put("mail.smtp.starttls.enable", Boolean.toString(cfg.starttls()));
    props.put("mail.smtp.ssl.enable", Boolean.toString(cfg.ssl()));
    props.put("mail.smtp.connectiontimeout", Integer.toString(cfg.connectionTimeoutMs()));
    props.put("mail.smtp.timeout", Integer.toString(cfg.readTimeoutMs()));
    props.put("mail.smtp.writetimeout", Integer.toString(cfg.writeTimeoutMs()));
    return sender;
  }
}
