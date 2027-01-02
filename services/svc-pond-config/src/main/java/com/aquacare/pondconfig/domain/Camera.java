package com.aquacare.pondconfig.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Aggregate root representing a farm camera registered in {@code pond_config_schema.cameras} with
 * a one-way BCrypt publish key hash for per-camera MediaMTX publish isolation (FR-FEED-005).
 */
@Entity
@Table(name = "cameras", schema = "pond_config_schema")
public class Camera {

  @Id
  @Column(name = "camera_code", nullable = false, updatable = false, length = 64)
  private String cameraCode;

  @Column(name = "publish_key_hash", nullable = false, length = 100)
  private String publishKeyHash;

  @Enumerated(EnumType.STRING)
  @Column(name = "status", nullable = false, length = 16)
  private CameraStatus status;

  @Column(name = "label", length = 120)
  private String label;

  @Column(name = "created_by", updatable = false)
  private UUID createdBy;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "key_rotated_at", nullable = false)
  private Instant keyRotatedAt;

  @Column(name = "revoked_at")
  private Instant revokedAt;

  protected Camera() {
  }

  public Camera(
      String cameraCode,
      String publishKeyHash,
      String label,
      UUID createdBy,
      Instant now) {
    this.cameraCode = CameraCode.requireValid(cameraCode);
    this.publishKeyHash = requireBcryptHash(publishKeyHash);
    this.status = CameraStatus.ACTIVE;
    this.label = label;
    this.createdBy = createdBy;
    this.createdAt = Objects.requireNonNull(now, "now must not be null");
    this.updatedAt = now;
    this.keyRotatedAt = now;
    this.revokedAt = null;
  }

  public boolean isActive() {
    return status == CameraStatus.ACTIVE;
  }

  public void rotateKeyHash(String newPublishKeyHash, Instant now) {
    this.publishKeyHash = requireBcryptHash(newPublishKeyHash);
    Instant timestamp = Objects.requireNonNull(now, "now must not be null");
    this.keyRotatedAt = timestamp;
    this.updatedAt = timestamp;
  }

  public void revoke(Instant now) {
    Instant timestamp = Objects.requireNonNull(now, "now must not be null");
    if (this.status != CameraStatus.REVOKED) {
      this.status = CameraStatus.REVOKED;
      this.revokedAt = timestamp;
      this.updatedAt = timestamp;
    }
  }

  public String getCameraCode() {
    return cameraCode;
  }

  public String getStreamPath() {
    return CameraCode.streamPathFor(cameraCode);
  }

  public String getPublishKeyHash() {
    return publishKeyHash;
  }

  public CameraStatus getStatus() {
    return status;
  }

  public String getLabel() {
    return label;
  }

  public UUID getCreatedBy() {
    return createdBy;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  public Instant getKeyRotatedAt() {
    return keyRotatedAt;
  }

  public Instant getRevokedAt() {
    return revokedAt;
  }

  @Override
  public String toString() {
    return "Camera{cameraCode='" + cameraCode + "', status=" + status + "}";
  }

  private static String requireBcryptHash(String candidate) {
    if (candidate == null || !candidate.startsWith("$2")) {
      throw new IllegalArgumentException("publishKeyHash must be a BCrypt hash.");
    }
    return candidate;
  }
}
