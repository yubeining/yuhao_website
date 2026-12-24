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
 * 质检附件（2026-12-23 需求方拍板）：返工 / 报废的照片或标注图纸，运营在判定之前给这一行上传。
 *
 * <p>上传和随货文件一样是两段式（PENDING → COMPLETED / REJECTED，按文件内容判类型）。提交质检时把选中的附件
 * 挂到拆出来的那一行上（{@code supplierOrderPartId}），挂上之后就不能再用到别的判定里。
 * 供应商只看得到、下载得到已经挂上的附件。
 */
@Entity
@Table(name = "qc_attachment")
class QcAttachment extends BaseEntity {

    enum Category {
        REWORK, SCRAP
    }

    enum UploadStatus {
        PENDING, COMPLETED, REJECTED
    }

    @JdbcTypeCode(SqlTypes.UUID)
    @Column(name = "supplier_order_id", columnDefinition = "uuid", nullable = false, updatable = false)
    private UUID supplierOrderId;

    @JdbcTypeCode(SqlTypes.UUID)
    @Column(name = "supplier_org_id", columnDefinition = "uuid", nullable = false, updatable = false)
    private UUID supplierOrgId;

    @JdbcTypeCode(SqlTypes.UUID)
    @Column(name = "source_supplier_order_part_id", columnDefinition = "uuid", nullable = false, updatable = false)
    private UUID sourceLineId;

    @JdbcTypeCode(SqlTypes.UUID)
    @Column(name = "supplier_order_part_id", columnDefinition = "uuid")
    private UUID lineId;

    @Enumerated(EnumType.STRING)
    @Column(name = "category", nullable = false, updatable = false)
    private Category category;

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
    @Column(name = "uploaded_by_ops_user_id", columnDefinition = "uuid", nullable = false, updatable = false)
    private UUID uploadedByOpsUserId;

    @Column(name = "completed_at", columnDefinition = "timestamp with time zone")
    private Instant completedAt;

    protected QcAttachment() {
    }

    QcAttachment(UUID supplierOrderId, UUID supplierOrgId, UUID sourceLineId, Category category, String storageKey,
                 String originalFilename, String declaredContentType, UUID uploadedByOpsUserId) {
        this.supplierOrderId = supplierOrderId;
        this.supplierOrgId = supplierOrgId;
        this.sourceLineId = sourceLineId;
        this.category = category;
        this.storageKey = storageKey;
        this.originalFilename = originalFilename;
        this.declaredContentType = declaredContentType;
        this.uploadedByOpsUserId = uploadedByOpsUserId;
    }

    /** 能挂到这一次判定上：同一行传的、类别对、传完了、还没挂过。 */
    boolean usableFor(UUID judgedLineId, Category wanted) {
        return sourceLineId.equals(judgedLineId) && category == wanted && uploadStatus == UploadStatus.COMPLETED
                && lineId == null;
    }

    void attachTo(UUID splitLineId) {
        this.lineId = splitLineId;
    }

    UUID getSupplierOrderId() {
        return supplierOrderId;
    }

    UUID getSupplierOrgId() {
        return supplierOrgId;
    }

    UUID getSourceLineId() {
        return sourceLineId;
    }

    UUID getLineId() {
        return lineId;
    }

    Category getCategory() {
        return category;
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
}
