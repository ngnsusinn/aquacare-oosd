package com.aquacare.notification.infrastructure;

import com.aquacare.notification.application.TelegramLinkService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Long-polls Telegram {@code getUpdates} to process one-time {@code /start <code>} account link
 * commands using a database lease row so multiple replicas never poll simultaneously (V-42).
 */
@Component
public class TelegramPollingScheduler {

  private static final Logger LOG = LoggerFactory.getLogger(TelegramPollingScheduler.class);

  private final NotificationProperties.Telegram config;
  private final TelegramBotClient botClient;
  private final TelegramLinkRepository linkRepository;
  private final TelegramLinkService linkService;
  private final Clock clock;

  public TelegramPollingScheduler(
      NotificationProperties properties,
      TelegramBotClient botClient,
      TelegramLinkRepository linkRepository,
      TelegramLinkService linkService,
      Clock clock) {
    this.config = properties.telegram();
    this.botClient = botClient;
    this.linkRepository = linkRepository;
    this.linkService = linkService;
    this.clock = clock;
  }

  @Scheduled(fixedDelayString = "${aquacare.telegram.poll-interval-ms:2000}")
  public void pollOnce() {
    if (!config.pollingEnabled() || !botClient.isConfigured()) {
      return;
    }
    Instant now = clock.instant();
    Optional<Long> maybeOffset =
        linkRepository.acquirePollLease(now, now.plusSeconds(config.leaseSeconds()));
    if (maybeOffset.isEmpty()) {
      return;
    }
    long offset = maybeOffset.get();
    long nextOffset = offset;
    try {
      List<TelegramBotClient.TelegramUpdate> updates =
          botClient.getUpdates(offset, config.pollTimeoutSeconds());
      for (TelegramBotClient.TelegramUpdate update : updates) {
        if (update.updateId() >= nextOffset) {
          nextOffset = update.updateId() + 1;
        }
        handleUpdate(update);
      }
      linkRepository.completePollLease(nextOffset, clock.instant());
    } catch (TelegramBotClient.TelegramApiException ex) {
      LOG.warn("Telegram getUpdates thất bại: {}", ex.getMessage());
      linkRepository.releasePollLease(clock.instant());
    } catch (RuntimeException ex) {
      LOG.warn("Lỗi xử lý Telegram update: {}", ex.getClass().getSimpleName());
      linkRepository.releasePollLease(clock.instant());
    }
  }

  private void handleUpdate(TelegramBotClient.TelegramUpdate update) {
    String text = update.text();
    if (!text.startsWith("/start")) {
      return;
    }
    if (!update.isPrivateChat()) {
      // Never consume a one-time link code or bind alerts to group/supergroup/channel chats (r5121719729).
      LOG.info("Từ chối lệnh /start từ chat không phải private (type={})", update.chatType());
      return;
    }
    String[] parts = text.split("\\s+");
    if (parts.length < 2) {
      botClient.sendMessage(
          update.chatId(),
          "Vui lòng tạo mã liên kết trên trang AquaCare rồi mở lại liên kết hoặc gửi /start <mã>.");
      return;
    }
    String code = parts[1].trim();
    boolean linked =
        linkService.completeLinking(code, update.chatId(), update.chatType(), update.username());
    if (linked) {
      botClient.sendMessage(
          update.chatId(), "Liên kết tài khoản AquaCare thành công. Bạn sẽ nhận cảnh báo tại đây.");
    } else {
      botClient.sendMessage(
          update.chatId(),
          "Mã liên kết không hợp lệ, đã sử dụng hoặc đã hết hạn. Vui lòng tạo mã mới trên AquaCare.");
    }
  }
}
