package com.mfg.domain.order;

import com.mfg.common.exception.BusinessException;
import com.mfg.common.security.PartyType;
import com.mfg.common.web.RequestContext;
import com.mfg.platform.storage.StorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 合同扫描件（2026-12-23 需求方拍板）：纸质合同线下签，运营或供应商上传扫描件，<b>第一个传完的文件就算签</b>。
 * <ul>
 *   <li>建了合同之后才能传（待签字或更后面的状态），单子没取消就行；签了之后还能补传。</li>
 *   <li>只有运营能下载（先校验、再落审计、最后给地址，§3 铁律 6）、能删除（软删）。</li>
 *   <li>删到一个不剩、而且还没有零件开工（仍是「已签 · 待开工」）：回到待签字，清掉签字时间和签字人。</li>
 * </ul>
 *
 * <p>文件类型沿用图纸白名单 {@code allowed-drawing-types}（2026-12-23 批准的方案），按文件内容判。
 *
 * <p>签字 / 回退和接单、退单、收回用同一把锁（生产订单行锁），并发时不会一边签一边退。
 * 供应商侧每个方法都显式收 {@code supplierOrgId}，查询带这个条件，别家的单一律 404（§3 铁律 1 / 2）。
 */
@Service
class ContractFileService {

    private static final Logger log = LoggerFactory.getLogger(ContractFileService.class);

    /** 能传扫描件的状态：建了合同之后、没取消。 */
    private static final Set<SupplierOrder.Status> UPLOADABLE = Set.of(SupplierOrder.Status.CONTRACT_PENDING,
            SupplierOrder.Status.CONTRACTED, SupplierOrder.Status.IN_PRODUCTION, SupplierOrder.Status.SHIPPED,
            SupplierOrder.Status.FULFILLED);
    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";
    private static final String KEY_PREFIX = "contract-scan/";
    private static final int HEAD_BYTES = 8192;

    private final SupplierOrderRepository supplierOrders;
    private final OpsOrderRepository opsOrders;
    private final SupplierOrderContractFileRepository files;
    private final SupplierOrderContractFileAccessLogRepository accessLog;
    private final SupplierOrderViews views;
    private final StorageService storage;
    private final TransactionTemplate tx;
    private final Duration signedUrlTtl;
    private final DrawingTypeGuard typeGuard;

    ContractFileService(SupplierOrderRepository supplierOrders, OpsOrderRepository opsOrders,
                        SupplierOrderContractFileRepository files,
                        SupplierOrderContractFileAccessLogRepository accessLog, SupplierOrderViews views,
                        StorageService storage, PlatformTransactionManager transactionManager,
                        @Value("${app.storage.signed-url-ttl-seconds}") long signedUrlTtlSeconds,
                        @Value("${app.storage.allowed-drawing-types}") String allowedTypes) {
        this.supplierOrders = supplierOrders;
        this.opsOrders = opsOrders;
        this.files = files;
        this.accessLog = accessLog;
        this.views = views;
        this.storage = storage;
        this.tx = new TransactionTemplate(transactionManager);
        this.signedUrlTtl = Duration.ofSeconds(signedUrlTtlSeconds);
        this.typeGuard = new DrawingTypeGuard(Set.copyOf(Arrays.asList(allowedTypes.split(","))));
    }

    // ---------- 上传：申请地址 ----------

    @Transactional
    public UploadTicket opsRequestUpload(UUID opsUserId, UUID supplierOrderId, String filename, String contentType) {
        SupplierOrder so = supplierOrders.findById(supplierOrderId)
                .orElseThrow(() -> BusinessException.notFound("dispatch.supplier_order_not_found"));
        return requestUpload(so, opsUserId, SupplierOrderContractFile.UploadedBy.OPS, filename, contentType);
    }

    @Transactional
    public UploadTicket supplierRequestUpload(UUID supplierOrgId, UUID userId, UUID supplierOrderId, String filename,
                                              String contentType) {
        SupplierOrder so = supplierOrders.findByIdAndSupplierOrgId(supplierOrderId, supplierOrgId)
                .orElseThrow(() -> BusinessException.notFound("dispatch.supplier_order_not_found"));
        return requestUpload(so, userId, SupplierOrderContractFile.UploadedBy.SUPPLIER, filename, contentType);
    }

    private UploadTicket requestUpload(SupplierOrder so, UUID userId, SupplierOrderContractFile.UploadedBy party,
                                       String filename, String contentType) {
        requireUploadable(so);
        if (!typeGuard.isAllowedExtension(filename)) {
            throw BusinessException.badRequest("dispatch.contract_file_type_not_allowed");
        }
        String signedType = contentType == null || contentType.isBlank() ? DEFAULT_CONTENT_TYPE : contentType.trim();
        // 对象名服务端生成，不含文件名（设计文档 2 §5.1）
        String key = KEY_PREFIX + UUID.randomUUID();
        SupplierOrderContractFile file = files.save(new SupplierOrderContractFile(so.getId(), so.getSupplierOrgId(),
                key, filename, signedType, userId, party));
        return new UploadTicket(file.getId(), storage.presignedPut(key, signedUrlTtl, signedType).toString(),
                signedType, Instant.now().plus(signedUrlTtl));
    }

    // ---------- 上传：传完之后 ----------

    public DispatchViews.OpsContractFile opsComplete(UUID supplierOrderId, UUID fileId) {
        SupplierOrderContractFile file = files.findByIdAndSupplierOrderId(fileId, supplierOrderId)
                .orElseThrow(() -> BusinessException.notFound("dispatch.contract_file_not_found"));
        SupplierOrderContractFile done = complete(file);
        return new DispatchViews.OpsContractFile(done.getId(), done.getOriginalFilename(), done.getUploadedBy().name(),
                done.getCompletedAt());
    }

    public DispatchViews.ContractFile supplierComplete(UUID supplierOrgId, UUID supplierOrderId, UUID fileId) {
        SupplierOrderContractFile file = files.findByIdAndSupplierOrderIdAndSupplierOrgId(fileId, supplierOrderId,
                        supplierOrgId)
                .orElseThrow(() -> BusinessException.notFound("dispatch.contract_file_not_found"));
        SupplierOrderContractFile done = complete(file);
        return new DispatchViews.ContractFile(done.getId(), done.getOriginalFilename(), done.getCompletedAt());
    }

    /**
     * 挪到新地址（签名 PUT 有效期内能反复传，不挪的话完成之后还能被悄悄换掉）、读文件头判类型，
     * 再在生产订单锁里：确认单子还能传 → 文件 COMPLETED → 单子还在待签字就签上。
     * 存储网络 IO 在事务外做；状态更新是只改 PENDING 行的条件更新，并发 / 重试只有一个生效。
     */
    private SupplierOrderContractFile complete(SupplierOrderContractFile file) {
        UUID fileId = file.getId();
        if (file.getUploadStatus() == SupplierOrderContractFile.UploadStatus.COMPLETED) {
            return file;
        }
        if (file.getUploadStatus() != SupplierOrderContractFile.UploadStatus.PENDING) {
            throw BusinessException.conflict("dispatch.contract_file_not_pending");
        }
        String uploadKey = file.getStorageKey();
        if (storage.head(uploadKey).isEmpty()) {
            throw BusinessException.conflict("dispatch.contract_file_object_missing");
        }
        String pinnedKey = KEY_PREFIX + UUID.randomUUID();
        storage.copy(uploadKey, pinnedKey);
        long size = storage.head(pinnedKey)
                .orElseThrow(() -> BusinessException.conflict("dispatch.contract_file_object_missing"))
                .sizeBytes();
        DrawingTypeGuard.Verdict verdict = typeGuard.inspect(file.getOriginalFilename(),
                storage.readRange(pinnedKey, 0, HEAD_BYTES));
        if (!verdict.accepted()) {
            storage.delete(pinnedKey);
            if (files.settleIfPending(fileId, SupplierOrderContractFile.UploadStatus.REJECTED, uploadKey,
                    verdict.detectedType(), size, null, Instant.now()) == 1) {
                storage.delete(uploadKey);
            }
            throw BusinessException.badRequest("dispatch.contract_file_type_not_allowed");
        }
        boolean settled;
        try {
            settled = Boolean.TRUE.equals(tx.execute(status -> settleAndSign(file, pinnedKey, verdict, size)));
        } catch (RuntimeException e) {
            deleteQuietly(pinnedKey);
            throw e;
        }
        if (settled) {
            deleteQuietly(uploadKey);
        } else {
            // 并发的另一次 complete 抢先了：它挪的那份才是这一行指向的
            deleteQuietly(pinnedKey);
        }
        SupplierOrderContractFile done = files.findById(fileId).orElseThrow();
        if (done.getUploadStatus() != SupplierOrderContractFile.UploadStatus.COMPLETED) {
            throw BusinessException.badRequest("dispatch.contract_file_type_not_allowed");
        }
        return done;
    }

    private boolean settleAndSign(SupplierOrderContractFile file, String pinnedKey, DrawingTypeGuard.Verdict verdict,
                                  long size) {
        requireUploadable(lockAndLoad(file.getSupplierOrderId()));
        Instant now = Instant.now();
        if (files.settleIfPending(file.getId(), SupplierOrderContractFile.UploadStatus.COMPLETED, pinnedKey,
                verdict.detectedType(), size, now, now) != 1) {
            return false;
        }
        // settleIfPending 清了持久化上下文，重新读一次
        SupplierOrder so = supplierOrders.findById(file.getSupplierOrderId()).orElseThrow();
        if (so.getStatus() == SupplierOrder.Status.CONTRACT_PENDING) {
            so.sign(file.getUploadedByUserId(), now);
            supplierOrders.saveAndFlush(so);
        }
        return true;
    }

    // ---------- 下载（只有运营：校验 → 签名 → 审计 → 返回） ----------

    /** 审计写不进去就抛，URL 不会离开服务端 —— 没有审计行就没有 URL。 */
    @Transactional
    public ViewUrl opsViewUrl(UUID opsUserId, UUID opsOrgId, UUID supplierOrderId, UUID fileId) {
        SupplierOrderContractFile file = requireActive(supplierOrderId, fileId);
        Instant now = Instant.now();
        String url = storage.presignedGet(file.getStorageKey(), signedUrlTtl, file.getOriginalFilename()).toString();
        accessLog.save(new SupplierOrderContractFileAccessLog(file.getId(), file.getSupplierOrderId(),
                file.getSupplierOrgId(), opsUserId, PartyType.OPERATOR, opsOrgId, RequestContext.traceId(), now));
        return new ViewUrl(url, now.plus(signedUrlTtl));
    }

    // ---------- 删除（只有运营，软删） ----------

    /** @return 删完之后还剩下的扫描件 */
    @Transactional
    public List<DispatchViews.OpsContractFile> opsDelete(UUID opsUserId, UUID supplierOrderId, UUID fileId) {
        SupplierOrder so = lockAndLoad(supplierOrderId);
        SupplierOrderContractFile file = requireActive(supplierOrderId, fileId);
        file.delete(opsUserId, Instant.now());
        files.saveAndFlush(file);
        if (so.getStatus() == SupplierOrder.Status.CONTRACTED && files.activeOf(supplierOrderId).isEmpty()) {
            so.unsign();
            supplierOrders.saveAndFlush(so);
        }
        return views.contractFilesForOps(supplierOrderId);
    }

    // ---------- helpers ----------

    private SupplierOrderContractFile requireActive(UUID supplierOrderId, UUID fileId) {
        return files.findByIdAndSupplierOrderId(fileId, supplierOrderId)
                .filter(f -> f.getUploadStatus() == SupplierOrderContractFile.UploadStatus.COMPLETED
                        && f.getDeletedAt() == null)
                .orElseThrow(() -> BusinessException.notFound("dispatch.contract_file_not_found"));
    }

    /** 先锁所属生产订单，再读供应商订单。锁之前只取 id、不读实体（为什么见 SupplierOrderRepository#findOpsOrderIdById）。 */
    private SupplierOrder lockAndLoad(UUID supplierOrderId) {
        UUID opsOrderId = supplierOrders.findOpsOrderIdById(supplierOrderId)
                .orElseThrow(() -> BusinessException.notFound("dispatch.supplier_order_not_found"));
        opsOrders.lockById(opsOrderId)
                .orElseThrow(() -> BusinessException.notFound("dispatch.supplier_order_not_found"));
        return supplierOrders.findById(supplierOrderId).orElseThrow();
    }

    private static void requireUploadable(SupplierOrder so) {
        if (UPLOADABLE.contains(so.getStatus())) {
            return;
        }
        throw so.getStatus() == SupplierOrder.Status.ACCEPTED
                ? BusinessException.conflict("dispatch.contract_missing")
                : BusinessException.conflict("dispatch.supplier_order_not_active");
    }

    private void deleteQuietly(String key) {
        try {
            storage.delete(key);
        } catch (RuntimeException e) {
            log.warn("failed to delete contract scan object: key={} reason={}", key, e.toString());
        }
    }
}
