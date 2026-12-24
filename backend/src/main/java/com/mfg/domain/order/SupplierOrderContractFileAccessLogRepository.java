package com.mfg.domain.order;

import org.springframework.data.jpa.repository.JpaRepository;

/** 合同扫描件下载审计。只增不改。 */
interface SupplierOrderContractFileAccessLogRepository
        extends JpaRepository<SupplierOrderContractFileAccessLog, Long> {
}
