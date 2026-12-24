package com.mfg.domain.order;

import com.mfg.common.security.PartyType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/**
 * 合同扫描件下载审计（CLAUDE.md §3 铁律 6）：每签发一次下载链接一行。只增不改，bigserial 主键。
 * 和随货文件审计一样不存 IP（2026-09-10 拍板）。只有运营能下载。
 */
@Entity
@Immutable
@Table(name = "supplier_order_contract_file_access_log")
class SupplierOrderContractFileAccessLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @JdbcTypeCode(SqlTypes.UUID)
    @Column(name = "file_id", columnDefinition = "uuid", nullable = false, updatable = false)
    private UUID fileId;

    @JdbcTypeCode(SqlTypes.UUID)
    @Column(name = "supplier_order_id", columnDefinition = "uuid", nullable = false, updatable = false)
    private UUID supplierOrderId;

    @JdbcTypeCode(SqlTypes.UUID)
    @Column(name = "supplier_org_id", columnDefinition = "uuid", nullable = false, updatable = false)
    private UUID supplierOrgId;

    @JdbcTypeCode(SqlTypes.UUID)
    @Column(name = "accessor_user_id", columnDefinition = "uuid", nullable = false, updatable = false)
    private UUID accessorUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "accessor_party_type", nullable = false, updatable = false)
    private PartyType accessorPartyType;

    @JdbcTypeCode(SqlTypes.UUID)
    @Column(name = "accessor_org_id", columnDefinition = "uuid", updatable = false)
    private UUID accessorOrgId;

    @Column(name = "trace_id", updatable = false)
    private String traceId;

    @Column(name = "accessed_at", columnDefinition = "timestamp with time zone", nullable = false, updatable = false)
    private Instant accessedAt;

    protected SupplierOrderContractFileAccessLog() {
    }

    SupplierOrderContractFileAccessLog(UUID fileId, UUID supplierOrderId, UUID supplierOrgId, UUID accessorUserId,
                                       PartyType accessorPartyType, UUID accessorOrgId, String traceId,
                                       Instant accessedAt) {
        this.fileId = fileId;
        this.supplierOrderId = supplierOrderId;
        this.supplierOrgId = supplierOrgId;
        this.accessorUserId = accessorUserId;
        this.accessorPartyType = accessorPartyType;
        this.accessorOrgId = accessorOrgId;
        this.traceId = traceId;
        this.accessedAt = accessedAt;
    }
}
