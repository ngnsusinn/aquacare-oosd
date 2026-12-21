package com.aquacare.pondconfig.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * Local read projection of provisioned device MACs (SRS B.2 PROVISIONED_MAC_PROJECTION, B.5.2).
 * Pre-seeded in Sprint 2; populated via commerce.device.provisioned events from Sprint 5.
 */
@Entity
@Table(name = "provisioned_mac_projection", schema = "pond_config_schema")
public class MacProjection {

  @Id
  @Column(name = "device_mac", nullable = false, updatable = false, length = 17)
  private String deviceMac;

  @Column(name = "owner_user_id")
  private UUID ownerUserId;

  @Column(name = "lifecycle_status", nullable = false, length = 32)
  private String lifecycleStatus;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  protected MacProjection() {
  }

  public MacProjection(
      String deviceMac, UUID ownerUserId, String lifecycleStatus, Instant now) {
    this.deviceMac = deviceMac;
    this.ownerUserId = ownerUserId;
    this.lifecycleStatus = lifecycleStatus;
    this.createdAt = now;
    this.updatedAt = now;
  }

  public boolean isOwnedOrUnassigned(UUID userId) {
    return ownerUserId == null || ownerUserId.equals(userId);
  }

  public String getDeviceMac() {
    return deviceMac;
  }

  public UUID getOwnerUserId() {
    return ownerUserId;
  }

  public String getLifecycleStatus() {
    return lifecycleStatus;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
