package com.mfg.domain.order;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 合同扫描件。一律带供应商订单 id 取；供应商侧再带供应商组织（§3 铁律 2）。 */
interface SupplierOrderContractFileRepository extends JpaRepository<SupplierOrderContractFile, UUID> {

    Optional<SupplierOrderContractFile> findByIdAndSupplierOrderId(UUID id, UUID supplierOrderId);

    Optional<SupplierOrderContractFile> findByIdAndSupplierOrderIdAndSupplierOrgId(UUID id, UUID supplierOrderId,
                                                                                 UUID supplierOrgId);

    /** 有效文件 = 传完了、没删的；按完成时间先后。 */
    List<SupplierOrderContractFile> findBySupplierOrderIdAndUploadStatusAndDeletedAtIsNullOrderByCompletedAtAsc(
            UUID supplierOrderId, SupplierOrderContractFile.UploadStatus uploadStatus);

    default List<SupplierOrderContractFile> activeOf(UUID supplierOrderId) {
        return findBySupplierOrderIdAndUploadStatusAndDeletedAtIsNullOrderByCompletedAtAsc(supplierOrderId,
                SupplierOrderContractFile.UploadStatus.COMPLETED);
    }

    /** 只改仍是 PENDING 的行：并发 / 重试的 complete 只有一个改到。 */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update SupplierOrderContractFile f set f.uploadStatus = :to, f.storageKey = :key, f.detectedType = :type,"
            + " f.sizeBytes = :size, f.completedAt = :completedAt, f.updatedAt = :now, f.version = f.version + 1"
            + " where f.id = :id and f.uploadStatus = com.mfg.domain.order.SupplierOrderContractFile.UploadStatus.PENDING")
    int settleIfPending(@Param("id") UUID id,
                        @Param("to") SupplierOrderContractFile.UploadStatus to,
                        @Param("key") String storageKey,
                        @Param("type") String detectedType,
                        @Param("size") Long sizeBytes,
                        @Param("completedAt") Instant completedAt,
                        @Param("now") Instant now);
}
