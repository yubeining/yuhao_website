package com.mfg.domain.order;

import com.mfg.common.exception.BusinessException;
import com.mfg.platform.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * 供应商发给平台的一批货。
 *
 * <p>一张供应商订单可能发不止一次：返工 / 重做的行修好后再点一次「发给平台」，发的就是那几行。
 * 所以单号不放在供应商订单上，每发一次记一条；零件行用 {@code supplier_shipment_id} 记自己是哪一批发出的。
 *
 * <p>发货方式（2026-12-06 拍板）：快递物流填承运商 + 运单号（2026-11-24），自送填送货人 + 电话；
 * 两种都必填预计送达日期。发货信息只增不改；唯一会变的是运营点「已收到」时记下的收货时间。
 */
@Entity
@Table(name = "supplier_shipment")
class SupplierShipment extends BaseEntity {

    enum Method {
        /** 快递物流：承运商 + 运单号 */
        COURIER,
        /** 自送：送货人 + 电话 */
        SELF
    }

    @JdbcTypeCode(SqlTypes.UUID)
    @Column(name = "supplier_order_id", columnDefinition = "uuid", nullable = false, updatable = false)
    private UUID supplierOrderId;

    @JdbcTypeCode(SqlTypes.UUID)
    @Column(name = "supplier_org_id", columnDefinition = "uuid", nullable = false, updatable = false)
    private UUID supplierOrgId;

    @Enumerated(EnumType.STRING)
    @Column(name = "method", nullable = false, updatable = false)
    private Method method;

    @Column(name = "carrier", updatable = false)
    private String carrier;

    @Column(name = "tracking_no", updatable = false)
    private String trackingNo;

    @Column(name = "driver_name", updatable = false)
    private String driverName;

    @Column(name = "driver_phone", updatable = false)
    private String driverPhone;

    /** 上线前的旧批次没有；新发货必填。 */
    @Column(name = "expected_arrival_date", updatable = false)
    private LocalDate expectedArrivalDate;

    @JdbcTypeCode(SqlTypes.UUID)
    @Column(name = "shipped_by_user_id", columnDefinition = "uuid", nullable = false, updatable = false)
    private UUID shippedByUserId;

    @Column(name = "shipped_at", columnDefinition = "timestamp with time zone", nullable = false, updatable = false)
    private Instant shippedAt;

    @Column(name = "received_at", columnDefinition = "timestamp with time zone")
    private Instant receivedAt;

    @JdbcTypeCode(SqlTypes.UUID)
    @Column(name = "received_by_ops_user_id", columnDefinition = "uuid")
    private UUID receivedByOpsUserId;

    protected SupplierShipment() {
    }

    private SupplierShipment(UUID supplierOrderId, UUID supplierOrgId, Method method, LocalDate expectedArrivalDate,
                             UUID shippedByUserId, Instant shippedAt) {
        this.supplierOrderId = supplierOrderId;
        this.supplierOrgId = supplierOrgId;
        this.method = method;
        this.expectedArrivalDate = expectedArrivalDate;
        this.shippedByUserId = shippedByUserId;
        this.shippedAt = shippedAt;
    }

    static SupplierShipment courier(UUID supplierOrderId, UUID supplierOrgId, String carrier, String trackingNo,
                                    LocalDate expectedArrivalDate, UUID shippedByUserId, Instant shippedAt) {
        SupplierShipment s = new SupplierShipment(supplierOrderId, supplierOrgId, Method.COURIER, expectedArrivalDate,
                shippedByUserId, shippedAt);
        s.carrier = carrier;
        s.trackingNo = trackingNo;
        return s;
    }

    static SupplierShipment self(UUID supplierOrderId, UUID supplierOrgId, String driverName, String driverPhone,
                                 LocalDate expectedArrivalDate, UUID shippedByUserId, Instant shippedAt) {
        SupplierShipment s = new SupplierShipment(supplierOrderId, supplierOrgId, Method.SELF, expectedArrivalDate,
                shippedByUserId, shippedAt);
        s.driverName = driverName;
        s.driverPhone = driverPhone;
        return s;
    }

    /** 运营点「已收到」：每批只能点一次。 */
    void receive(UUID opsUserId, Instant now) {
        if (receivedAt != null) {
            throw BusinessException.conflict("production.already_received");
        }
        this.receivedAt = now;
        this.receivedByOpsUserId = opsUserId;
    }

    UUID getSupplierOrderId() {
        return supplierOrderId;
    }

    Method getMethod() {
        return method;
    }

    String getCarrier() {
        return carrier;
    }

    String getTrackingNo() {
        return trackingNo;
    }

    String getDriverName() {
        return driverName;
    }

    String getDriverPhone() {
        return driverPhone;
    }

    LocalDate getExpectedArrivalDate() {
        return expectedArrivalDate;
    }

    Instant getShippedAt() {
        return shippedAt;
    }

    Instant getReceivedAt() {
        return receivedAt;
    }
}
