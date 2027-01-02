package com.aquacare.commerceops.api;

import com.aquacare.commerceops.application.PackageCatalogService;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public hardware package catalog endpoints (GET /api/v1/packages, GET /api/v1/packages/{id}).
 */
@RestController
@RequestMapping("/api/v1/packages")
public class PackageController {

  private final PackageCatalogService catalogService;
  private final OrderRequestParser requestParser;

  public PackageController(
      PackageCatalogService catalogService, OrderRequestParser requestParser) {
    this.catalogService = catalogService;
    this.requestParser = requestParser;
  }

  @GetMapping
  public List<HardwarePackageResponse> listPackages() {
    return catalogService.listPackages().stream().map(HardwarePackageResponse::from).toList();
  }

  @GetMapping("/{packageId}")
  public HardwarePackageResponse getPackage(@PathVariable("packageId") String rawPackageId) {
    UUID packageId = requestParser.parseUuid(rawPackageId, "packageId");
    return HardwarePackageResponse.from(catalogService.getPackage(packageId));
  }
}
