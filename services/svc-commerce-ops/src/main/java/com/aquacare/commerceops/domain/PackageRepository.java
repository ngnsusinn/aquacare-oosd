package com.aquacare.commerceops.domain;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistence port for AquaCare hardware packages and atomic inventory adjustments.
 */
public interface PackageRepository {

  List<HardwarePackage> findAllActive();

  Optional<HardwarePackage> findActiveById(UUID packageId);

  Optional<HardwarePackage> findActiveByIdForUpdate(UUID packageId);

  boolean reserveStock(UUID packageId, int quantity, Instant updatedAt);

  void releaseStock(UUID packageId, int quantity, Instant updatedAt);
}
