package com.aquacare.pondconfig.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * MediaMTX external HTTP authentication webhook payload (OOP-82, MediaMTX v1.12).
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
    return "MediaAuthRequest[user="
        + user
        + ", password=[REDACTED], token=[REDACTED], ip="
        + ip
        + ", action="
        + action
        + ", path="
        + path
        + ", protocol="
        + protocol
        + ", id="
        + id
        + ", query=[REDACTED]]";
  }
}
