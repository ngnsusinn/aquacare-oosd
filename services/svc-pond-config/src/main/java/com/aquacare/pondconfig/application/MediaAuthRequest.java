package com.aquacare.pondconfig.application;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Payload sent by MediaMTX HTTP external authentication webhook to
 * {@code POST /internal/camera/auth}. Sensitive fields are always redacted in {@link #toString()}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MediaAuthRequest(
    String user,
    String password,
    String token,
    String ip,
    String action,
    String path,
    String protocol,
    String id,
    String query) {

  @Override
  public String toString() {
    return "MediaAuthRequest{"
        + "user='" + user + '\''
        + ", password=[REDACTED]"
        + ", token=[REDACTED]"
        + ", ip='" + ip + '\''
        + ", action='" + action + '\''
        + ", path='" + path + '\''
        + ", protocol='" + protocol + '\''
        + ", id='" + id + '\''
        + ", query=[REDACTED]"
        + '}';
  }
}
