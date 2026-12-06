package com.mfg.domain.order;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface SupplierShipmentRepository extends JpaRepository<SupplierShipment, UUID> {

    List<SupplierShipment> findBySupplierOrderIdOrderByShippedAtAsc(UUID supplierOrderId);

    Optional<SupplierShipment> findByIdAndSupplierOrderId(UUID id, UUID supplierOrderId);
}
