package com.mfg.domain.order;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 质检附件。一律带供应商订单 id 取；供应商侧再带供应商组织（§3 铁律 2）。 */
interface QcAttachmentRepository extends JpaRepository<QcAttachment, UUID> {

    Optional<QcAttachment> findByIdAndSupplierOrderId(UUID id, UUID supplierOrderId);

    Optional<QcAttachment> findByIdAndSupplierOrderIdAndSupplierOrgId(UUID id, UUID supplierOrderId,
                                                                    UUID supplierOrgId);

    List<QcAttachment> findByIdInAndSupplierOrderId(Collection<UUID> ids, UUID supplierOrderId);

    /** 已经挂到行上的（判定之后的记录），按上传先后。 */
    List<QcAttachment> findBySupplierOrderIdAndLineIdIsNotNullOrderByCreatedAtAsc(UUID supplierOrderId);

    /** 只改仍是 PENDING 的行：并发 / 重试的 complete 只有一个改到。 */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update QcAttachment a set a.uploadStatus = :to, a.storageKey = :key, a.detectedType = :type,"
            + " a.sizeBytes = :size, a.completedAt = :completedAt, a.updatedAt = :now, a.version = a.version + 1"
            + " where a.id = :id and a.uploadStatus = com.mfg.domain.order.QcAttachment.UploadStatus.PENDING")
    int settleIfPending(@Param("id") UUID id,
                        @Param("to") QcAttachment.UploadStatus to,
                        @Param("key") String storageKey,
                        @Param("type") String detectedType,
                        @Param("size") Long sizeBytes,
                        @Param("completedAt") Instant completedAt,
                        @Param("now") Instant now);
}
