package com.mfg.domain.order;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * 派单相关的对外视图（白名单字段，CLAUDE.md §3 铁律 5）。
 *
 * <p>★ 分两组：{@code Ops*} 给运营，带客户信息；{@code Supplier*} 给供应商，<b>不含任何客户信息</b>
 * （客户组织 id / 名称、客户订单 id / 名称都不给，D8 / D13；2026-09-18 定供应商只看得到零件名称 + 图号、材料、表面处理、数量、交期、图纸）。
 * 新加字段先想清楚是哪一组的。
 */
public final class DispatchViews {

    private DispatchViews() {
    }

    // ---------- 运营 ----------

    /** 派单池里的一行：已确认报价、还没分配的客户零件行。 */
    public record PoolLine(UUID customerOrderPartId, UUID customerOrderId, UUID customerOrgId, String customerName,
                           String orderTitle, String code, String partName, int quantity, String material,
                           String surfaceTreatment, Instant submittedAt) {
    }

    public record OpsOrderSummary(UUID id, String status, String dispatchMode, LocalDate supplierDueDate,
                                  Instant dispatchedAt, int lineCount, int totalQuantity, int customerCount,
                                  String acceptedSupplierName, Instant createdAt) {
    }

    public record OpsOrderDetail(UUID id, String status, String dispatchMode, int dispatchRound,
                                 LocalDate supplierDueDate, Instant dispatchedAt, Instant createdAt,
                                 List<OpsLine> lines, List<OpsOffer> offers, List<OpsSupplierOrder> supplierOrders) {
    }

    /**
     * {@code status} / {@code replacesPartId} / {@code supersededBy} 只有供应商订单的叶子行有
     * （生产进度 + 质检，文档 12 §1）；派单池和生产订单自己的行没有，字段不出现在响应里。
     */
    public record OpsLine(UUID id, UUID customerOrderPartId, UUID customerOrderId, UUID customerOrgId,
                          String customerName, String orderTitle, String code, String partName, int quantity,
                          String material, String surfaceTreatment, String status, UUID replacesPartId,
                          UUID supersededBy) {
    }

    public record OpsOffer(UUID supplierOrgId, String supplierName, int dispatchRound, String status,
                           Instant respondedAt) {
    }

    /** {@code contractFiles}：有效的合同扫描件（传完、没删），按上传先后（2026-12-23）。 */
    public record OpsSupplierOrder(UUID id, UUID supplierOrgId, String supplierName, String status,
                                   LocalDate supplierDueDate, Instant acceptedAt, Instant contractCreatedAt,
                                   Instant signedAt, Instant cancelledAt, String cancelReason,
                                   List<OpsContractFile> contractFiles) {
    }

    /** 运营看的合同扫描件：文件名、上传方（{@code OPS} / {@code SUPPLIER}）、上传时间。存储 key 和上传人不对外。 */
    public record OpsContractFile(UUID id, String originalFilename, String uploadedBy, Instant completedAt) {
    }

    /** 运营的生产与质检页：一张已签字的供应商订单 + 它的零件行（2026-09-20）。 */
    public record OpsProductionOrder(UUID id, UUID opsOrderId, UUID supplierOrgId, String supplierName, String status,
                                     LocalDate supplierDueDate, Instant acceptedAt, Instant signedAt,
                                     List<OpsLine> lines, List<Shipment> shipments, List<QcRecord> qcRecords) {
    }

    /**
     * 质检记录（2026-12-23）：返工 / 报废拆出来的那一行的原因和附件，{@code lineId} 是拆出来的行。
     * 运营和供应商看的是同一份（供应商能看全部，不设内部备注），里面没有客户信息。
     */
    public record QcRecord(UUID lineId, String category, String reason, List<QcAttachmentView> attachments) {
    }

    public record QcAttachmentView(UUID id, String originalFilename) {
    }

    /**
     * 供应商发给平台的一批（2026-11-24）：承运商 / 运单号 / 发出时间 / 这一批发了哪几行。
     * 2026-12-06 加：发货方式、自送的送货人 / 电话、预计送达、运营确认收到的时间（不含是谁点的）。
     * 运营和供应商看的是同一份，里面没有客户信息，两组都能用。
     */
    public record Shipment(UUID id, String method, String carrier, String trackingNo, String driverName,
                           String driverPhone, LocalDate expectedArrivalDate, Instant shippedAt, Instant receivedAt,
                           List<UUID> lineIds) {
    }

    /** 批量 / 整单分配的结果（2026-12-06）：都进了哪一张生产订单（可能是这次新建的）、放进去了哪几行。 */
    public record BatchAllocation(UUID opsOrderId, List<UUID> customerOrderPartIds) {
    }

    public record Allocation(UUID customerOrderPartId, List<AllocatedPart> parts) {
    }

    public record AllocatedPart(UUID opsOrderId, UUID opsOrderLineId, int quantity) {
    }

    // ---------- 供应商（不含客户信息） ----------

    public record SupplierOfferSummary(UUID id, String dispatchMode, LocalDate supplierDueDate, Instant dispatchedAt,
                                       int lineCount, int totalQuantity) {
    }

    public record SupplierOffer(UUID id, String dispatchMode, LocalDate supplierDueDate, Instant dispatchedAt,
                                List<SupplierLine> lines) {
    }

    /**
     * {@code code} 是客户的图号（2026-09-18 定可以给供应商看）。
     * {@code status} / {@code replacesPartId} 是生产进度，只有接单之后的行才有；派单大厅里的行没有。
     */
    public record SupplierLine(UUID id, String code, String partName, int quantity, String material,
                               String surfaceTreatment, List<FileView> files, String status, UUID replacesPartId) {
    }

    /** {@code contractFiles}：有效的合同扫描件，供应商只看得到文件名和上传时间、不能下载（2026-12-23）。 */
    public record SupplierOrderView(UUID id, UUID opsOrderId, String status, LocalDate supplierDueDate,
                                    Instant acceptedAt, Instant contractCreatedAt, Instant signedAt,
                                    Instant cancelledAt, String cancelReason, List<SupplierLine> lines,
                                    List<Shipment> shipments, List<ContractFile> contractFiles,
                                    List<QcRecord> qcRecords) {
    }

    public record ContractFile(UUID id, String originalFilename, Instant completedAt) {
    }

    public record Declined(UUID id, String status) {
    }
}
