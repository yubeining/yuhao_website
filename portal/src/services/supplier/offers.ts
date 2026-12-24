/**
 * 供应商端：派给我的 / 市场上的单、接单、拒接、我的订单、退单（后端 SupplierOfferController / SupplierPriceController）。
 *
 * ★ 这里拿到的都不含客户信息（客户是谁、对客价）—— 后端就不给。
 * ★ 对供价：接单前按我当前的折率现算，接单时锁定。
 */

import { http, putToSignedUrl } from '../core/http'
import type { FileView, UploadTicket, ViewUrl } from '../customer/parts'
import type { PagedResponse } from '../customer/orders'

export interface SupplierOfferSummary {
    id: string
    dispatchMode: 'TARGETED' | 'MARKET'
    supplierDueDate: string
    dispatchedAt: string
    lineCount: number
    totalQuantity: number
}

/** 叶子零件行。`status` / `replacesPartId` 只有接单之后的行才有，派单大厅里的行没有。 */
export interface SupplierLine {
    id: string
    code: string
    partName: string
    quantity: number
    material?: string | null
    surfaceTreatment?: string | null
    files: FileView[]
    status?: LineStatus | null
    /** 这一行是从哪一行拆出来的（返工 / 重做件） */
    replacesPartId?: string | null
}

export type LineStatus =
    | 'PENDING' | 'IN_PRODUCTION' | 'PRODUCED' | 'QC_PENDING' | 'QC_PASSED'
    | 'SUPERSEDED' | 'SCRAPPED' | 'CANCELLED'

export interface SupplierOffer {
    id: string
    dispatchMode: 'TARGETED' | 'MARKET'
    supplierDueDate: string
    dispatchedAt: string
    lines: SupplierLine[]
}

export interface SupplierOrderView {
    id: string
    opsOrderId: string
    status: 'ACCEPTED' | 'CONTRACT_PENDING' | 'CONTRACTED' | 'IN_PRODUCTION' | 'SHIPPED' | 'FULFILLED' | 'CANCELLED'
    supplierDueDate: string
    acceptedAt: string
    contractCreatedAt?: string | null
    signedAt?: string | null
    cancelledAt?: string | null
    cancelReason?: 'WITHDRAWN' | 'REVOKED' | 'SIGN_TIMEOUT' | null
    lines: SupplierLine[]
    /** 发给平台的每一批（返工修好再发会多一条），按发出时间排 */
    shipments: SupplierShipmentView[]
    /** 合同扫描件：只有文件名和上传时间，供应商不能下载（2026-12-23） */
    contractFiles: SupplierContractFile[]
    /** 返工 / 报废拆出来那一行的原因和附件（2026-12-23：供应商能看全部、能下载） */
    qcRecords: QcRecord[]
}

/** 质检记录：lineId 是拆出来的那一行。运营和供应商看的是同一份。 */
export interface QcRecord {
    lineId: string
    category: 'REWORK' | 'SCRAP'
    reason: string
    attachments: QcAttachmentView[]
}

export interface QcAttachmentView {
    id: string
    originalFilename: string
}

export interface SupplierContractFile {
    id: string
    originalFilename: string
    completedAt: string
}

/** 发货方式（2026-12-06）：快递物流 / 自送 */
export type ShipMethod = 'COURIER' | 'SELF'

/**
 * 供应商发给平台的一批。lineIds 是这一批发出的零件行。
 * 快递物流有承运商 + 运单号（2026-11-24），自送有送货人 + 电话（2026-12-06）。
 * 预计送达和收货时间是 2026-12-06 加的：上线前的旧批次没有预计送达，且都按已收到处理。
 */
export interface SupplierShipmentView {
    id: string
    method: ShipMethod
    carrier?: string | null
    trackingNo?: string | null
    driverName?: string | null
    driverPhone?: string | null
    expectedArrivalDate?: string | null
    shippedAt: string
    /** 运营点「已收到」的时间；没收到之前为空 */
    receivedAt?: string | null
    lineIds: string[]
}

export type ShipInput =
    | { method: 'COURIER'; carrier: string; trackingNo: string; expectedArrivalDate: string }
    | { method: 'SELF'; driverName: string; driverPhone: string; expectedArrivalDate: string }

export interface LinePrice {
    lineId: string
    unitPriceCny: number
    lineTotalCny: number
}

export interface OfferPrice {
    opsOrderId: string
    total: number
    lines: LinePrice[]
}

export interface OrderPrice {
    supplierOrderId: string
    total: number
    lines: LinePrice[]
}

export function listSupplierOffers(page = 1, pageSize = 20): Promise<PagedResponse<SupplierOfferSummary>> {
    return http.get<PagedResponse<SupplierOfferSummary>>(`/supplier/offers?page=${page}&pageSize=${pageSize}`)
}

export function getSupplierOffer(id: string): Promise<SupplierOffer> {
    return http.get<SupplierOffer>(`/supplier/offers/${id}`)
}

export function acceptSupplierOffer(id: string): Promise<SupplierOrderView> {
    return http.post<SupplierOrderView>(`/supplier/offers/${id}/accept`)
}

export function declineSupplierOffer(id: string): Promise<unknown> {
    return http.post(`/supplier/offers/${id}/decline`)
}

export function supplierOfferFileUrl(id: string, lineId: string, fileId: string): Promise<ViewUrl> {
    return http.get<ViewUrl>(`/supplier/offers/${id}/lines/${lineId}/files/${fileId}/view-url`)
}

/** 预览用：不带 attachment，PDF / 图片在浏览器里直接显示。 */
export function supplierOfferFilePreviewUrl(id: string, lineId: string, fileId: string): Promise<ViewUrl> {
    return http.get<ViewUrl>(`/supplier/offers/${id}/lines/${lineId}/files/${fileId}/preview-url`)
}

export function listSupplierOrders(page = 1, pageSize = 20): Promise<PagedResponse<SupplierOrderView>> {
    return http.get<PagedResponse<SupplierOrderView>>(`/supplier/orders?page=${page}&pageSize=${pageSize}`)
}

/** 传一份合同扫描件：第一个传完的文件就算签，签完退不了也改不了（2026-12-23）。 */
export async function uploadSupplierContractFile(id: string, file: File): Promise<SupplierContractFile> {
    const base = `/supplier/orders/${id}/contract-files`
    const ticket = await http.post<UploadTicket>(base, { filename: file.name, contentType: file.type })
    await putToSignedUrl(ticket.uploadUrl, file, ticket.contentType)
    return http.post<SupplierContractFile>(`${base}/${ticket.fileId}/complete`)
}

export function withdrawSupplierOrder(id: string): Promise<SupplierOrderView> {
    return http.post<SupplierOrderView>(`/supplier/orders/${id}/withdraw`)
}

/** 报开工（2026-09-20：只报开工 / 完工，不报件数）。 */
export function startSupplierLine(orderId: string, lineId: string): Promise<SupplierOrderView> {
    return http.post<SupplierOrderView>(`/supplier/orders/${orderId}/lines/${lineId}/start`)
}

export function producedSupplierLine(orderId: string, lineId: string): Promise<SupplierOrderView> {
    return http.post<SupplierOrderView>(`/supplier/orders/${orderId}/lines/${lineId}/produced`)
}

/** 发给平台：整单全部完工才能发；返工 / 重做的行做完后再发那几行。 */
export function shipSupplierOrder(orderId: string, input: ShipInput): Promise<SupplierOrderView> {
    return http.post<SupplierOrderView>(`/supplier/orders/${orderId}/ship`, input)
}

export function supplierOrderFileUrl(id: string, lineId: string, fileId: string): Promise<ViewUrl> {
    return http.get<ViewUrl>(`/supplier/orders/${id}/lines/${lineId}/files/${fileId}/view-url`)
}

/** 预览用：不带 attachment，PDF / 图片在浏览器里直接显示。 */
export function supplierOrderFilePreviewUrl(id: string, lineId: string, fileId: string): Promise<ViewUrl> {
    return http.get<ViewUrl>(`/supplier/orders/${id}/lines/${lineId}/files/${fileId}/preview-url`)
}

export function supplierOfferPrices(opsOrderIds: string[]): Promise<OfferPrice[]> {
    if (!opsOrderIds.length) return Promise.resolve([])
    return http.get<OfferPrice[]>(`/supplier/offer-prices?opsOrderIds=${opsOrderIds.join(',')}`)
}

export function supplierOrderPrices(): Promise<OrderPrice[]> {
    return http.get<OrderPrice[]>('/supplier/order-prices')
}

/** 质检附件下载地址：每签发一次后端落一行审计。 */
export function supplierQcAttachmentUrl(id: string, attachmentId: string): Promise<ViewUrl> {
    return http.get<ViewUrl>(`/supplier/orders/${id}/qc-attachments/${attachmentId}/url`)
}
