package com.mfg.domain.order;

import com.mfg.common.exception.BusinessException;
import com.mfg.common.security.PartyType;
import com.mfg.common.web.RequestContext;
import com.mfg.platform.storage.StorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;

/**
 * 质检附件的上传和下载（2026-12-23 需求方拍板）。附件挂到哪一行、原因必填这些规则在
 * {@link ProductionService#qc} 里判，这里只管文件本身。
 * <ul>
 *   <li>只有运营能传，而且只能给<b>待质检</b>的行传（判定之前）。</li>
 *   <li>运营、本单供应商都能下载已经挂到行上的附件：先校验、再落审计、最后给地址（§3 铁律 6）。</li>
 * </ul>
 *
 * <p>文件类型沿用图纸白名单 {@code allowed-drawing-types}（照片和标注图纸都在里面），按文件内容判。
 */
@Service
class QcAttachmentService {

    private static final Logger log = LoggerFactory.getLogger(QcAttachmentService.class);

    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";
    private static final String KEY_PREFIX = "qc-attachment/";
    private static final int HEAD_BYTES = 8192;

    private final SupplierOrderRepository supplierOrders;
    private final SupplierOrderPartRepository supplierParts;
    private final QcAttachmentRepository attachments;
    private final QcAttachmentAccessLogRepository accessLog;
    private final StorageService storage;
    private final Duration signedUrlTtl;
    private final DrawingTypeGuard typeGuard;

    QcAttachmentService(SupplierOrderRepository supplierOrders, SupplierOrderPartRepository supplierParts,
                        QcAttachmentRepository attachments, QcAttachmentAccessLogRepository accessLog,
                        StorageService storage,
                        @Value("${app.storage.signed-url-ttl-seconds}") long signedUrlTtlSeconds,
                        @Value("${app.storage.allowed-drawing-types}") String allowedTypes) {
        this.supplierOrders = supplierOrders;
        this.supplierParts = supplierParts;
        this.attachments = attachments;
        this.accessLog = accessLog;
        this.storage = storage;
        this.signedUrlTtl = Duration.ofSeconds(signedUrlTtlSeconds);
        this.typeGuard = new DrawingTypeGuard(Set.copyOf(Arrays.asList(allowedTypes.split(","))));
    }

    // ---------- 上传（只有运营） ----------

    @Transactional
    public UploadTicket opsRequestUpload(UUID opsUserId, UUID supplierOrderId, UUID lineId, String category,
                                         String filename, String contentType) {
        SupplierOrder so = supplierOrders.findById(supplierOrderId)
                .orElseThrow(() -> BusinessException.notFound("dispatch.supplier_order_not_found"));
        SupplierOrderPart line = supplierParts.findById(lineId).filter(p -> p.getSupplierOrderId().equals(so.getId()))
                .orElseThrow(() -> BusinessException.notFound("production.line_not_found"));
        if (line.getFulfillmentStatus() != SupplierOrderPart.FulfillmentStatus.QC_PENDING) {
            throw BusinessException.conflict("production.line_not_shipped");
        }
        QcAttachment.Category cat = parseCategory(category);
        if (!typeGuard.isAllowedExtension(filename)) {
            throw BusinessException.badRequest("production.qc_attachment_type_not_allowed");
        }
        String signedType = contentType == null || contentType.isBlank() ? DEFAULT_CONTENT_TYPE : contentType.trim();
        // 对象名服务端生成，不含文件名（设计文档 2 §5.1）
        String key = KEY_PREFIX + UUID.randomUUID();
        QcAttachment a = attachments.save(new QcAttachment(so.getId(), so.getSupplierOrgId(), line.getId(), cat, key,
                filename, signedType, opsUserId));
        return new UploadTicket(a.getId(), storage.presignedPut(key, signedUrlTtl, signedType).toString(),
                signedType, Instant.now().plus(signedUrlTtl));
    }

    /**
     * 挪到新地址（签名 PUT 有效期内能反复传，不挪的话传完之后还能被悄悄换掉）、读文件头判类型，再把这一行
     * 从 PENDING 改成 COMPLETED / REJECTED（条件更新，并发 / 重试只有一个生效）。存储 IO 不在事务里。
     */
    public DispatchViews.QcAttachmentView opsComplete(UUID supplierOrderId, UUID lineId, UUID attachmentId) {
        QcAttachment a = attachments.findByIdAndSupplierOrderId(attachmentId, supplierOrderId)
                .filter(x -> x.getSourceLineId().equals(lineId))
                .orElseThrow(() -> BusinessException.notFound("production.qc_attachment_not_found"));
        if (a.getUploadStatus() == QcAttachment.UploadStatus.COMPLETED) {
            return view(a);
        }
        if (a.getUploadStatus() != QcAttachment.UploadStatus.PENDING) {
            throw BusinessException.conflict("production.qc_attachment_not_pending");
        }
        String uploadKey = a.getStorageKey();
        if (storage.head(uploadKey).isEmpty()) {
            throw BusinessException.conflict("production.qc_attachment_object_missing");
        }
        String pinnedKey = KEY_PREFIX + UUID.randomUUID();
        storage.copy(uploadKey, pinnedKey);
        long size = storage.head(pinnedKey)
                .orElseThrow(() -> BusinessException.conflict("production.qc_attachment_object_missing"))
                .sizeBytes();
        DrawingTypeGuard.Verdict verdict = typeGuard.inspect(a.getOriginalFilename(),
                storage.readRange(pinnedKey, 0, HEAD_BYTES));
        Instant now = Instant.now();
        if (!verdict.accepted()) {
            deleteQuietly(pinnedKey);
            if (attachments.settleIfPending(attachmentId, QcAttachment.UploadStatus.REJECTED, uploadKey,
                    verdict.detectedType(), size, null, now) == 1) {
                deleteQuietly(uploadKey);
            }
            throw BusinessException.badRequest("production.qc_attachment_type_not_allowed");
        }
        if (attachments.settleIfPending(attachmentId, QcAttachment.UploadStatus.COMPLETED, pinnedKey,
                verdict.detectedType(), size, now, now) == 1) {
            deleteQuietly(uploadKey);
        } else {
            // 并发的另一次 complete 抢先了：它挪的那份才是这一行指向的
            deleteQuietly(pinnedKey);
        }
        QcAttachment done = attachments.findById(attachmentId).orElseThrow();
        if (done.getUploadStatus() != QcAttachment.UploadStatus.COMPLETED) {
            throw BusinessException.badRequest("production.qc_attachment_type_not_allowed");
        }
        return view(done);
    }

    // ---------- 下载（运营 / 本单供应商：校验 → 签名 → 审计 → 返回） ----------

    /** 审计写不进去就抛，URL 不会离开服务端 —— 没有审计行就没有 URL。 */
    @Transactional
    public ViewUrl opsViewUrl(UUID opsUserId, UUID opsOrgId, UUID supplierOrderId, UUID attachmentId) {
        QcAttachment a = attachments.findByIdAndSupplierOrderId(attachmentId, supplierOrderId)
                .filter(QcAttachmentService::recorded)
                .orElseThrow(() -> BusinessException.notFound("production.qc_attachment_not_found"));
        return issue(a, opsUserId, PartyType.OPERATOR, opsOrgId);
    }

    @Transactional
    public ViewUrl supplierViewUrl(UUID supplierOrgId, UUID userId, UUID supplierOrderId, UUID attachmentId) {
        QcAttachment a = attachments.findByIdAndSupplierOrderIdAndSupplierOrgId(attachmentId, supplierOrderId,
                        supplierOrgId)
                .filter(QcAttachmentService::recorded)
                .orElseThrow(() -> BusinessException.notFound("production.qc_attachment_not_found"));
        return issue(a, userId, PartyType.SUPPLIER, supplierOrgId);
    }

    private ViewUrl issue(QcAttachment a, UUID userId, PartyType party, UUID orgId) {
        Instant now = Instant.now();
        String url = storage.presignedGet(a.getStorageKey(), signedUrlTtl, a.getOriginalFilename()).toString();
        accessLog.save(new QcAttachmentAccessLog(a.getId(), a.getSupplierOrderId(), a.getSupplierOrgId(), userId,
                party, orgId, RequestContext.traceId(), now));
        return new ViewUrl(url, now.plus(signedUrlTtl));
    }

    // ---------- helpers ----------

    /** 已经挂到质检记录上的才看得到、下载得到（判定之前传的还不算记录）。 */
    private static boolean recorded(QcAttachment a) {
        return a.getUploadStatus() == QcAttachment.UploadStatus.COMPLETED && a.getLineId() != null;
    }

    private static QcAttachment.Category parseCategory(String category) {
        try {
            return QcAttachment.Category.valueOf(category);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw BusinessException.badRequest("production.qc_attachment_category_invalid");
        }
    }

    private static DispatchViews.QcAttachmentView view(QcAttachment a) {
        return new DispatchViews.QcAttachmentView(a.getId(), a.getOriginalFilename());
    }

    private void deleteQuietly(String key) {
        try {
            storage.delete(key);
        } catch (RuntimeException e) {
            log.warn("failed to delete qc attachment object: key={} reason={}", key, e.toString());
        }
    }
}
