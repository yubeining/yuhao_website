/**
 * 派单相关的状态 → 药丸 / 文案。运营端和供应商端共用，集中在这里，不在页面里写字面量。
 */

import type { PillSpec } from '../../components/ui'
import type { CancelReason, DispatchMode, LineStatus, OpsOrderStatus, SupplierOrderStatus, SupplierShipmentView } from '../../services'
import type { Strings } from '../../i18n/strings'
import { fmtDateTime } from '../../lib/format'

export const opsOrderSt = (t: Strings): Record<OpsOrderStatus, PillSpec> => ({
    ASSEMBLING: ['ne', t.dispatch.opsOrder.ASSEMBLING],
    OFFERED: ['wa', t.dispatch.opsOrder.OFFERED],
    PUBLISHED: ['wa', t.dispatch.opsOrder.PUBLISHED],
    ASSIGNED: ['ok', t.dispatch.opsOrder.ASSIGNED],
    FULFILLED: ['ok', t.dispatch.opsOrder.FULFILLED],
})

export const dispatchMode = (t: Strings): Record<DispatchMode, string> => ({
    TARGETED: t.dispatch.mode.TARGETED,
    MARKET: t.dispatch.mode.MARKET,
})

export const offerSt = (t: Strings): Record<'OFFERED' | 'DECLINED' | 'REVOKED', PillSpec> => ({
    OFFERED: ['wa', t.dispatch.offer.OFFERED],
    DECLINED: ['ba', t.dispatch.offer.DECLINED],
    REVOKED: ['ne', t.dispatch.offer.REVOKED],
})

export const supplierOrderSt = (t: Strings): Record<SupplierOrderStatus, PillSpec> => ({
    ACCEPTED: ['in', t.dispatch.supplierOrder.ACCEPTED],
    CONTRACT_PENDING: ['wa', t.dispatch.supplierOrder.CONTRACT_PENDING],
    CONTRACTED: ['ok', t.dispatch.supplierOrder.CONTRACTED],
    IN_PRODUCTION: ['in', t.dispatch.supplierOrder.IN_PRODUCTION],
    SHIPPED: ['wa', t.dispatch.supplierOrder.SHIPPED],
    FULFILLED: ['ok', t.dispatch.supplierOrder.FULFILLED],
    CANCELLED: ['ne', t.dispatch.supplierOrder.CANCELLED],
})

/**
 * 叶子零件行的状态（2026-09-20）。运营端和供应商端共用同一套文案 ——
 * 这一层本来就是同一件事的两个视角，两边说法不一致会当场引起争议。
 */
export const lineSt = (t: Strings): Record<LineStatus, PillSpec> => ({
    PENDING: ['ne', t.dispatch.line.PENDING],
    IN_PRODUCTION: ['in', t.dispatch.line.IN_PRODUCTION],
    PRODUCED: ['wa', t.dispatch.line.PRODUCED],
    QC_PENDING: ['wa', t.dispatch.line.QC_PENDING],
    QC_PASSED: ['ok', t.dispatch.line.QC_PASSED],
    SUPERSEDED: ['ne', t.dispatch.line.SUPERSEDED],
    SCRAPPED: ['ba', t.dispatch.line.SCRAPPED],
    CANCELLED: ['ne', t.dispatch.line.CANCELLED],
})

/** 一批发货是谁、怎么发的（2026-12-06）：快递物流写承运商 + 单号，自送写送货人 + 电话；后面跟预计送达（旧批次没有就不写）。 */
export const shipmentHead = (t: Strings, b: SupplierShipmentView): string => {
    const when = fmtDateTime(new Date(b.shippedAt))
    const head = b.method === 'SELF'
        ? t.shipping.selfBatch(b.driverName ?? '', b.driverPhone ?? '', when)
        : t.shipping.batch(b.carrier ?? '', b.trackingNo ?? '', when)
    return b.expectedArrivalDate ? `${head} · ${t.shipping.expectedOn(b.expectedArrivalDate)}` : head
}

/** 一批发货的一行说明：{@link shipmentHead} 再跟「已收到 时间」/「运输中」。运营端和供应商端看的是同一句。 */
export const shipmentText = (t: Strings, b: SupplierShipmentView): string => {
    const got = b.receivedAt ? t.shipping.receivedOn(fmtDateTime(new Date(b.receivedAt))) : t.shipping.inTransit
    return `${shipmentHead(t, b)} · ${got}`
}

/** 还没被运营点「已收到」的批次里发出的零件行：这些行状态虽是待质检，实际还在路上。 */
export const inTransitLineIds = (shipments: SupplierShipmentView[]): Set<string> =>
    new Set(shipments.filter((b) => !b.receivedAt).flatMap((b) => b.lineIds))

/** 行状态药丸；在路上的待质检行显示「运输中」。 */
export const linePill = (t: Strings, status: LineStatus, inTransit: boolean): PillSpec =>
    status === 'QC_PENDING' && inTransit ? ['in', t.shipping.inTransit] : lineSt(t)[status]

export const cancelReason = (t: Strings): Record<CancelReason, string> => ({
    WITHDRAWN: t.dispatch.cancelReason.WITHDRAWN,
    REVOKED: t.dispatch.cancelReason.REVOKED,
    SIGN_TIMEOUT: t.dispatch.cancelReason.SIGN_TIMEOUT,
})

/**
 * 生产订单的显示编号：id 的前 8 位。编号规则至今没定（和零件编号同一个待定项），
 * 先用 id 片段区分，不编一个像样的单号。
 */
export const shortId = (id: string) => id.slice(0, 8).toUpperCase()
