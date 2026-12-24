package com.mfg.domain.order;

import com.mfg.platform.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/**
 * 合同扫描件（2026-12-23 需求方拍板）：纸质合同线下签，运营或供应商上传扫描件，第一个传完就算签。
 *
 * <p>上传和随货文件一样是两段式：申请时建 {@code PENDING} 行 + 签名 PUT；complete 读文件头判类型，
 * 对得上 {@code COMPLETED}、对不上 {@code REJECTED}。只有运营能下载、能删除；删除是软删，审计还能查到。
 */
@Entity
@Table(name = "supplier_order_contract_file")
class SupplierOrderContractFile extends BaseEntity {

    enum UploadStatus {
        PENDING, COMPLETED, REJECTED
    }

    /** 哪一方传的：运营页上显示「上传方」。 */
    enum UploadedBy {
        OPS, SUPPLIER
    }

    @JdbcTypeCode(SqlTypes.UUID)
    @Column(name = "supplier_order_id", columnDefinition = "uuid", nullable = false, updatable = false)
    private UUID supplierOrderId;

    @JdbcTypeCode(SqlTypes.UUID)
    @Column(name = "supplier_org_id", columnDefinition = "uuid", nullable = false, updatable = false)
    private UUID supplierOrgId;

    // complete 时换成服务端挪过去的新地址，所以不是只写一次
    @Column(name = "storage_key", nullable = false)
    private String storageKey;

    @Column(name = "original_filename", nullable = false, updatable = false)
    private String originalFilename;

    @Column(name = "declared_content_type", updatable = false)
    private String declaredContentType;

    @Column(name = "detected_type")
    private String detectedType;

    @Column(name = "size_bytes")
    private Long sizeBytes;

    @Enumerated(EnumType.STRING)
    @Column(name = "upload_status", nullable = false)
    private UploadStatus uploadStatus = UploadStatus.PENDING;

    @JdbcTypeCode(SqlTypes.UUID)
    @Column(name = "uploaded_by_user_id", columnDefinition = "uuid", nullable = false, updatable = false)
    private UUID uploadedByUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "uploaded_by_party", nullable = false, updatable = false)
    private UploadedBy uploadedBy;

    @Column(name = "completed_at", columnDefinition = "timestamp with time zone")
    private Instant completedAt;

    @Column(name = "deleted_at", columnDefinition = "timestamp with time zone")
    private Instant deletedAt;

    @JdbcTypeCode(SqlTypes.UUID)
    @Column(name = "deleted_by_user_id", columnDefinition = "uuid")
    private UUID deletedByUserId;

    protected SupplierOrderContractFile() {
    }

    SupplierOrderContractFile(UUID supplierOrderId, UUID supplierOrgId, String storageKey, String originalFilename,
                              String declaredContentType, UUID uploadedByUserId, UploadedBy uploadedBy) {
        this.supplierOrderId = supplierOrderId;
        this.supplierOrgId = supplierOrgId;
        this.storageKey = storageKey;
        this.originalFilename = originalFilename;
        this.declaredContentType = declaredContentType;
        this.uploadedByUserId = uploadedByUserId;
        this.uploadedBy = uploadedBy;
    }

    void delete(UUID opsUserId, Instant now) {
        this.deletedAt = now;
        this.deletedByUserId = opsUserId;
    }

    UUID getSupplierOrderId() {
        return supplierOrderId;
    }

    UUID getSupplierOrgId() {
        return supplierOrgId;
    }

    String getStorageKey() {
        return storageKey;
    }

    String getOriginalFilename() {
        return originalFilename;
    }

    UploadStatus getUploadStatus() {
        return uploadStatus;
    }

    UUID getUploadedByUserId() {
        return uploadedByUserId;
    }

    UploadedBy getUploadedBy() {
        return uploadedBy;
    }

    Instant getCompletedAt() {
        return completedAt;
    }

    Instant getDeletedAt() {
        return deletedAt;
    }
}
