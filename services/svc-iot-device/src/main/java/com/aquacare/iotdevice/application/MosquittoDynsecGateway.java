package com.aquacare.iotdevice.application;

/**
 * Cổng giao tiếp với plugin Mosquitto Dynamic Security ({@code $CONTROL/dynamic-security/v1}) để
 * cấp mới, xoay vòng mật khẩu và vô hiệu hóa tài khoản MQTT theo từng MAC thiết bị (OOP-52).
 */
public interface MosquittoDynsecGateway {

  /**
   * Tạo role ACL chính xác cho thiết bị và tạo client MQTT tương ứng (tự phục hồi nếu client đã
   * tồn tại trên broker do lỗi cục bộ trước đó).
   */
  void createOrRecoverDevice(String compactMac, String roleName, char[] rawPassword);

  /**
   * Xoay vòng mật khẩu cho thiết bị hiện có (ngắt phiên cũ, đặt mật khẩu mới, gán lại role nếu
   * thiếu, bật lại client; hoặc tạo mới nếu broker bị đặt lại dữ liệu).
   */
  void rotateDevicePassword(String compactMac, String roleName, char[] rawPassword);

  /** Vô hiệu hóa client MQTT trên broker và ngắt kết nối phiên hiện hành của thiết bị. */
  void disableDevice(String compactMac);
}
