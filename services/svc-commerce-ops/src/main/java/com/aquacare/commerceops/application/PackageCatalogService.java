package com.aquacare.commerceops.application;

import com.aquacare.commerceops.domain.HardwarePackage;
import com.aquacare.commerceops.domain.PackageRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only application service for the public AquaCare hardware package catalog (FR-COM-001).
 */
@Service
public class PackageCatalogService {

  private final PackageRepository packageRepository;

  public PackageCatalogService(PackageRepository packageRepository) {
    this.packageRepository = packageRepository;
  }

  @Transactional(readOnly = true)
  public List<HardwarePackage> listPackages() {
    return packageRepository.findAllActive();
  }

  @Transactional(readOnly = true)
  public HardwarePackage getPackage(UUID packageId) {
    return packageRepository
        .findActiveById(packageId)
        .orElseThrow(() -> new PackageNotFoundException(packageId));
  }
}
