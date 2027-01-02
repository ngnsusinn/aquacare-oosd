package com.aquacare.pondconfig.infrastructure;

import com.aquacare.pondconfig.domain.ActuatorConfig;
import com.aquacare.pondconfig.domain.RelayCode;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * JPA repository for pond actuator relay configurations.
 */
public interface ActuatorConfigRepository extends JpaRepository<ActuatorConfig, UUID> {

  List<ActuatorConfig> findByPondId(UUID pondId);

  Optional<ActuatorConfig> findByPondIdAndRelayCode(UUID pondId, RelayCode relayCode);
}
