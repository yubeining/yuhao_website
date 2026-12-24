/**
 * 运营端：生产进度 + 质检（后端 OpsProductionController，2026-09-20 拍板）。
 *
 * 供应商报开工 / 完工 → 整单发到平台 → 这里按件数判 合格 / 返工 / 报废（三个数之和 = 该行件数）。
 * 报废件本轮只能「原厂重做」：同一家、不加钱，另开一行从头走。
 */

import { http, putToSignedUrl } from '../core/http'
import type { OpsLine, SupplierOrderStatus } from './dispatch'
import type { PagedResponse } from '../customer/orders'
import type { UploadTicket, ViewUrl } from '../customer/parts'
import type { QcAttachmentView, QcRecord, SupplierShipmentView } from '../supplier/offers'

export interface OpsProductionOrder {
    id: string
    opsOrderId: string
    supplierOrgId: string
    supplierName?: string | null
    status: SupplierOrderStatus
    supplierDueDate: string
    acceptedAt: string
    signedAt?: string | null
    lines: OpsLine[]
    /** 供应商每次发给平台的一批：方式、单号或送货人、预计送达、是否已收到 */
    shipments: SupplierShipmentView[]
    /** 返工 / 报废拆出来那一行的原因和附件（2026-12-23） */
    qcRecords: QcRecord[]
}

/** 判定：返工 / 报废件数不为 0 的那一类要带原因和至少一个附件；是 0 的那一类不带。 */
export interface QcJudgement {
    pass: number
    rework: number
    scrap: number
    reworkReason?: string
    scrapReason?: string
    reworkAttachmentIds: string[]
    scrapAttachmentIds: string[]
}

export function listProduction(page = 1, pageSize = 20): Promise<PagedResponse<OpsProductionOrder>> {
    return http.get<PagedResponse<OpsProductionOrder>>(`/ops/production?page=${page}&pageSize=${pageSize}`)
}

/** pass + rework + scrap 必须等于该行件数，否则后端 400。 */
export function qcLine(supplierOrderId: string, lineId: string, judgement: QcJudgement): Promise<OpsProductionOrder> {
    return http.post<OpsProductionOrder>(`/ops/supplier-orders/${supplierOrderId}/lines/${lineId}/qc`, judgement)
}

/** 给待质检的行传一个返工 / 报废附件（判定之前），返回附件 id 和文件名。 */
export async function uploadQcAttachment(supplierOrderId: string, lineId: string, category: 'REWORK' | 'SCRAP',
                                         file: File): Promise<QcAttachmentView> {
    const base = `/ops/supplier-orders/${supplierOrderId}/lines/${lineId}/qc-attachments`
    const ticket = await http.post<UploadTicket>(base, { category, filename: file.name, contentType: file.type })
    await putToSignedUrl(ticket.uploadUrl, file, ticket.contentType)
    return http.post<QcAttachmentView>(`${base}/${ticket.fileId}/complete`)
}

/** 下载地址：每签发一次后端落一行审计。 */
export function opsQcAttachmentUrl(supplierOrderId: string, attachmentId: string): Promise<ViewUrl> {
    return http.get<ViewUrl>(`/ops/supplier-orders/${supplierOrderId}/qc-attachments/${attachmentId}/url`)
}

/** 运营确认这一批已收到（2026-12-06）：收到之后这一批的行才能质检，每批只能点一次。 */
export function receiveShipment(supplierOrderId: string, shipmentId: string): Promise<OpsProductionOrder> {
    return http.post<OpsProductionOrder>(`/ops/supplier-orders/${supplierOrderId}/shipments/${shipmentId}/receive`)
}

export function remakeLine(supplierOrderId: string, lineId: string): Promise<OpsProductionOrder> {
    return http.post<OpsProductionOrder>(`/ops/supplier-orders/${supplierOrderId}/lines/${lineId}/remake`)
}
