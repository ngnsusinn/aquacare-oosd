package com.aquacare.iotdevice.domain;

/** Loại lệnh MQTT gửi xuống bo mạch (OOP-41, OOP-87). */
public enum DeviceCommandType {
  RELAY,
  SET_MASK,
  SET_RELAY_SCHEDULE
}
