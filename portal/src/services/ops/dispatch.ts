/**
 * 运营端：派单（后端 OpsDispatchController / SupplierPriceController）。
 *
 * 2026-09-18 拍板：一行可拆给几张生产订单，一次拆完（各份之和 = 该行数量）；每张生产订单二选一：
 * 定向派几家 / 挂全市场，先到先得；签字前可收回。对供价 = 原价 × 折率，由后端算。
 */

import { http, putToSignedUrl } from '../core/http'
import type { PagedResponse } from '../customer/orders'
import type { UploadTicket, ViewUrl } from '../customer/parts'
// 叶子零件行的状态是供应侧的词汇，定义在供应商 service 里，这里只引用，不再定义一份
import type { LineStatus } from '../supplier/offers'

export type OpsOrderStatus = 'ASSEMBLING' | 'OFFERED' | 'PUBLISHED' | 'ASSIGNED' | 'FULFILLED'
export type DispatchMode = 'TARGETED' | 'MARKET'

export interface PoolLine {
    customerOrderPartId: string
    customerOrderId: string
    customerOrgId: string
    customerName?: string | null
    orderTitle?: string | null
    code: string
    partName: string
    quantity: number
    material?: string | null
    surfaceTreatment?: string | null
    submittedAt?: string | null
}

export interface OpsOrderSummary {
    id: string
    status: OpsOrderStatus
    dispatchMode?: DispatchMode | null
    supplierDueDate?: string | null
    dispatchedAt?: string | null
    lineCount: number
    totalQuantity: number
    customerCount: number
    acceptedSupplierName?: string | null
    createdAt: string
}

export interface OpsLine {
    id: string
    customerOrderPartId: string
    customerOrderId: string
    customerOrgId: string
    customerName?: string | null
    orderTitle?: string | null
    code: string
    partName: string
    quantity: number
    material?: string | null
    surfaceTreatment?: string | null
    /** 下面三个只有供应商订单的叶子行才有（生产进度 + 质检拆行的溯源） */
    status?: LineStatus | null
    replacesPartId?: string | null
    supersededBy?: string | null
}


export interface OpsOffer {
    supplierOrgId: string
    supplierName?: string | null
    dispatchRound: number
    status: 'OFFERED' | 'DECLINED' | 'REVOKED'
    respondedAt?: string | null
}

export type SupplierOrderStatus =
    | 'ACCEPTED' | 'CONTRACT_PENDING' | 'CONTRACTED' | 'IN_PRODUCTION' | 'SHIPPED' | 'FULFILLED' | 'CANCELLED'
export type CancelReason = 'WITHDRAWN' | 'REVOKED' | 'SIGN_TIMEOUT'

export interface OpsSupplierOrder {
    id: string
    supplierOrgId: string
    supplierName?: string | null
    status: SupplierOrderStatus
    supplierDueDate: string
    acceptedAt: string
    contractCreatedAt?: string | null
    signedAt?: string | null
    cancelledAt?: string | null
    cancelReason?: CancelReason | null
    /** 有效的合同扫描件（传完、没删），按上传先后（2026-12-23） */
    contractFiles: OpsContractFile[]
}

/** 合同扫描件：上传方是运营还是供应商。只有运营能下载、删除。 */
export interface OpsContractFile {
    id: string
    originalFilename: string
    uploadedBy: 'OPS' | 'SUPPLIER'
    completedAt: string
}

export interface OpsOrderDetail {
    id: string
    status: OpsOrderStatus
    dispatchMode?: DispatchMode | null
    dispatchRound: number
    supplierDueDate?: string | null
    dispatchedAt?: string | null
    createdAt: string
    lines: OpsLine[]
    offers: OpsOffer[]
    supplierOrders: OpsSupplierOrder[]
}

export interface OpsSupplierPrice {
    supplierOrgId: string
    supplierName: string
    discountRate: number
    total: number
    lines: { opsOrderLineId: string; quantity: number; baseUnitPriceCny: number; unitPriceCny: number; lineTotalCny: number }[]
}

/** 待派列表的筛选条件（2026-12-23）。空的不传；给了几个就要同时满足。材料 / 表面处理、图号是包含关键字就算。 */
export interface PoolFilter {
    customerOrgId?: string
    customerOrderId?: string
    materialSurface?: string
    code?: string
}

export function dispatchPool(page = 1, pageSize = 20, filter: PoolFilter = {}): Promise<PagedResponse<PoolLine>> {
    const q = new URLSearchParams({ page: String(page), pageSize: String(pageSize) })
    for (const [k, v] of Object.entries(filter)) if (v) q.set(k, v)
    return http.get<PagedResponse<PoolLine>>(`/ops/dispatch/pool?${q}`)
}

/** 各份数量之和必须等于该行数量。 */
export function allocateLine(customerOrderPartId: string, parts: { opsOrderId: string; quantity: number }[]): Promise<unknown> {
    return http.post('/ops/dispatch/allocate', { customerOrderPartId, parts })
}

/** 批量 / 整单分配的结果：进了哪一张生产订单（不传 opsOrderId 时是新建的那张）。 */
export interface BatchAllocation {
    opsOrderId: string
    customerOrderPartIds: string[]
}

/** 批量分配（2026-12-06）：每行全部件数进同一张生产订单；opsOrderId 不传 = 新建一张。一行不能分，整批都不分。 */
export function allocateBatch(customerOrderPartIds: string[], opsOrderId?: string): Promise<BatchAllocation> {
    return http.post<BatchAllocation>('/ops/dispatch/allocate-batch', { customerOrderPartIds, opsOrderId })
}

/** 整单分配（2026-12-06）：这张客户订单还没分的行全部放进去。 */
export function allocateOrder(customerOrderId: string, opsOrderId?: string): Promise<BatchAllocation> {
    return http.post<BatchAllocation>('/ops/dispatch/allocate-order', { customerOrderId, opsOrderId })
}

/** 整行所有份一起撤。 */
export function unallocateLine(customerOrderPartId: string): Promise<unknown> {
    return http.post('/ops/dispatch/unallocate', { customerOrderPartId })
}

export function listOpsDispatchOrders(status?: OpsOrderStatus, page = 1, pageSize = 20): Promise<PagedResponse<OpsOrderSummary>> {
    const q = `page=${page}&pageSize=${pageSize}${status ? `&status=${status}` : ''}`
    return http.get<PagedResponse<OpsOrderSummary>>(`/ops/ops-orders?${q}`)
}

export function createOpsDispatchOrder(): Promise<OpsOrderDetail> {
    return http.post<OpsOrderDetail>('/ops/ops-orders')
}

export function getOpsDispatchOrder(id: string): Promise<OpsOrderDetail> {
    return http.get<OpsOrderDetail>(`/ops/ops-orders/${id}`)
}

/** 只能删组装中、一行都没有的。 */
export function deleteOpsDispatchOrder(id: string): Promise<unknown> {
    return http.delete(`/ops/ops-orders/${id}`)
}

export function offerOpsOrder(id: string, supplierOrgIds: string[], supplierDueDate: string): Promise<OpsOrderDetail> {
    return http.post<OpsOrderDetail>(`/ops/ops-orders/${id}/offer`, { supplierOrgIds, supplierDueDate })
}

export function publishOpsOrder(id: string, supplierDueDate: string): Promise<OpsOrderDetail> {
    return http.post<OpsOrderDetail>(`/ops/ops-orders/${id}/publish`, { supplierDueDate })
}

export function recallOpsOrder(id: string): Promise<OpsOrderDetail> {
    return http.post<OpsOrderDetail>(`/ops/ops-orders/${id}/recall`)
}

export function revokeOpsOrderSupplier(id: string): Promise<OpsOrderDetail> {
    return http.post<OpsOrderDetail>(`/ops/ops-orders/${id}/revoke-supplier`)
}

/** 建合同：把供应商订单推到「待上传合同扫描件」。合同线下签，不生成 PDF（2026-12-23）。 */
export function createSupplierContract(supplierOrderId: string): Promise<OpsSupplierOrder> {
    return http.post<OpsSupplierOrder>(`/ops/supplier-orders/${supplierOrderId}/contract`)
}

/** 作废合同：回到「已接单、等合同」，可以重建。签过字的作废不了。 */
export function cancelSupplierContract(supplierOrderId: string): Promise<OpsSupplierOrder> {
    return http.delete<OpsSupplierOrder>(`/ops/supplier-orders/${supplierOrderId}/contract`)
}

/**
 * 运营传一份合同扫描件：申请上传 → 浏览器直传对象存储 → 通知后端按内容判类型。
 * 第一个传完的文件就算签（2026-12-23）。
 */
export async function uploadOpsContractFile(supplierOrderId: string, file: File): Promise<OpsContractFile> {
    const base = `/ops/supplier-orders/${supplierOrderId}/contract-files`
    const ticket = await http.post<UploadTicket>(base, { filename: file.name, contentType: file.type })
    await putToSignedUrl(ticket.uploadUrl, file, ticket.contentType)
    return http.post<OpsContractFile>(`${base}/${ticket.fileId}/complete`)
}

/** 下载地址：每签发一次后端落一行审计。 */
export function opsContractFileUrl(supplierOrderId: string, fileId: string): Promise<ViewUrl> {
    return http.get<ViewUrl>(`/ops/supplier-orders/${supplierOrderId}/contract-files/${fileId}/url`)
}

/** 删除（软删）：删光、还没开工时单子回到「待上传合同扫描件」。返回还剩下的扫描件。 */
export function deleteOpsContractFile(supplierOrderId: string, fileId: string): Promise<OpsContractFile[]> {
    return http.delete<OpsContractFile[]>(`/ops/supplier-orders/${supplierOrderId}/contract-files/${fileId}`)
}

/** 每家可派单供应商按当前折率的对供价。 */
export function opsSupplierPrices(id: string): Promise<OpsSupplierPrice[]> {
    return http.get<OpsSupplierPrice[]>(`/ops/ops-orders/${id}/supplier-prices`)
}
