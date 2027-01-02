package com.aquacare.iotdevice.domain;

/**
 * Trạng thái vòng đời của một tác vụ OTA; tách rõ {@code VERIFYING} và {@code REBOOTING} theo SRS
 * FR-DEV-003 và OOP-57. Thứ hạng tăng đơn điệu để bỏ qua bản tin lùi bước hoặc đến trễ.
 */
public enum OtaJobStatus {
  PENDING(0, false),
  DOWNLOADING(1, false),
  VERIFYING(2, false),
  FLASHING(3, false),
  REBOOTING(4, false),
  SUCCEEDED(5, true),
  ROLLED_BACK(5, true),
  FAILED(5, true);

  private final int rank;
  private final boolean terminal;

  OtaJobStatus(int rank, boolean terminal) {
    this.rank = rank;
    this.terminal = terminal;
  }

  public int rank() {
    return rank;
  }

  public boolean isTerminal() {
    return terminal;
  }

  public boolean isActive() {
    return !terminal;
  }

  /**
   * Kiểm tra phép chuyển trạng thái hợp lệ: không rời trạng thái kết thúc và không lùi về bước
   * trước. Cho phép giữ nguyên trạng thái đang chạy để cập nhật phần trăm tiến trình.
   */
  public boolean canTransitionTo(OtaJobStatus next) {
    if (next == null || terminal) {
      return false;
    }
    if (next == PENDING) {
      return false;
    }
    return next.rank >= this.rank;
  }

  public static OtaJobStatus parseProgressStatus(String raw) {
    if (raw == null || raw.isBlank()) {
      throw new IllegalArgumentException("status tiến trình OTA không được rỗng");
    }
    return switch (raw.trim()) {
      case "DOWNLOADING" -> DOWNLOADING;
      case "VERIFYING" -> VERIFYING;
      case "FLASHING" -> FLASHING;
      case "REBOOTING" -> REBOOTING;
      case "SUCCEEDED" -> SUCCEEDED;
      case "ROLLED_BACK" -> ROLLED_BACK;
      case "FAILED" -> FAILED;
      default -> throw new IllegalArgumentException("status tiến trình OTA không hợp lệ");
    };
  }
}
