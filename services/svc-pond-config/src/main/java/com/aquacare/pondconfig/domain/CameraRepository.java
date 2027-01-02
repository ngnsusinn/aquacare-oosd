package com.aquacare.pondconfig.domain;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Persistence contract for {@link Camera} catalog entries in {@code pond_config_schema.cameras}.
 */
public interface CameraRepository extends JpaRepository<Camera, String> {

  List<Camera> findAllByOrderByCreatedAtDescCameraCodeAsc();

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT c FROM Camera c WHERE c.cameraCode = :cameraCode")
  Optional<Camera> findByCameraCodeForUpdate(@Param("cameraCode") String cameraCode);
}
