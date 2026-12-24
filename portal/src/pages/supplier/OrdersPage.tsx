/**
 * 我的订单 —— 接下的单（含已取消的）、价格（接单时锁定）、看图、退单（2026-09-18 拍板）。
 *
 * ★ 合同（2026-12-23 改）：平台建好合同后，纸质合同线下签，这里上传扫描件 —— 第一个传上来就算签，之后还能补传。
 *   只看得到文件名和上传时间，不能下载、不能删。原来的「签字确认」按钮和 7 天签字期限都去掉了。
 * ★ 签字前可以退单；签完锁定，退不了也改不了。
 * ★ 价格是接单那一刻按你的折率锁定的，之后平台改折率不影响。
 * ★ 生产（2026-09-20）：签完字之后每一行有「开工」「完工」两个动作 —— **只报这两个，不报件数**。
 *   整单全部完工才能「发给平台」。质检判返工 / 重做的行会以新行出现在这张单里，做完再发一次。
 * ★ 发给平台（2026-11-24）：弹框填承运商 + 运单号，两个都必填；每发一次记一批，卡片上列出各批单号。
 */

import { usePageParam } from '../../components/usePageParam'
import { useCallback, useEffect, useState } from 'react'
import { useBusy } from '../../components/useBusy'
import { Banner, Card, CardBody, CardFoot, CardHead, Empty, Fields, Fld, Hello, Page, Pending, pill, TableWrap } from '../../components/ui'
import { errorText } from '../../i18n/errorText'
import { Pagination } from '../../components/Pagination'
import { useI18n } from '../../i18n/I18nProvider'
import { fmtDateTime, M, X } from '../../lib/format'
import { FilePreviewModal, previewKindOf, type PreviewKind } from '../../components/FilePreviewModal'
import {
    listSupplierOrders, producedSupplierLine, shipSupplierOrder, startSupplierLine,
    supplierOrderFilePreviewUrl, supplierOrderFileUrl, supplierOrderPrices, supplierQcAttachmentUrl, uploadSupplierContractFile,
    withdrawSupplierOrder,
    type OrderPrice, type ShipMethod, type SupplierOrderView,
} from '../../services'
import { cancelReason, inTransitLineIds, linePill, shipmentText, shortId, supplierOrderSt } from '../ops/dispatchStatus'
import { DatePicker, localTodayISO } from '../../components/DatePicker'
import { useConfirm } from '../../components/ConfirmDialog'
import { QcRecordView } from '../../components/QcRecordView'
import { Modal } from '../../components/Modal'
import { Field, Input } from '../../components/form'

/** 签完字之后才谈得上生产；取消的单什么都不做。 */
const IN_PRODUCTION_FLOW = ['CONTRACTED', 'IN_PRODUCTION', 'SHIPPED', 'FULFILLED']

export function SupplierOrdersPage() {
    const { t } = useI18n()
    const [askConfirm, confirmDialog] = useConfirm()
    const [orders, setOrders] = useState<SupplierOrderView[] | null>(null)
    const [total, setTotal] = useState(0)
    const [page, setPage] = usePageParam()
    const [prices, setPrices] = useState<Record<string, OrderPrice>>({})
    const [err, setErr] = useState<string | null>(null)
    const { busy, run } = useBusy((e) => setErr(errorText(t, e)))
    const [preview, setPreview] = useState<{ name: string; url: string; kind: PreviewKind; orderId: string; lineId: string; fileId: string } | null>(null)
    /** 正在填发货信息的那张单 */
    const [shipFor, setShipFor] = useState<SupplierOrderView | null>(null)
    const [method, setMethod] = useState<ShipMethod>('COURIER')
    const [carrier, setCarrier] = useState('')
    const [trackingNo, setTrackingNo] = useState('')
    const [driverName, setDriverName] = useState('')
    const [driverPhone, setDriverPhone] = useState('')
    const [eta, setEta] = useState('')
    const [shipTried, setShipTried] = useState(false)

    const load = useCallback(async (pageNo: number) => {
        try {
            const [pg, ps] = await Promise.all([listSupplierOrders(pageNo, 20), supplierOrderPrices()])
            setPrices(Object.fromEntries(ps.map((p) => [p.supplierOrderId, p])))
            setOrders(pg.items)
            setTotal(pg.total)
            setErr(null)
        } catch (e) {
            setErr(errorText(t, e))
        }
    }, [t])

    useEffect(() => { void load(page) }, [load, page])

    const uploadScan = (orderId: string, input: HTMLInputElement) => {
        const file = input.files?.[0]
        input.value = ''
        if (!file) return
        act(() => uploadSupplierContractFile(orderId, file))
    }

    const withdraw = async (o: SupplierOrderView) => {
        if (!(await askConfirm(t.supplier.orders.withdrawConfirm, { danger: true }))) return
        act(() => withdrawSupplierOrder(o.id))
    }

    /** 传扫描件 / 退单 / 开工 / 完工 / 发货：调完接口重新加载当前页。 */
    const act = (fn: () => Promise<unknown>) => run(async () => {
        await fn()
        await load(page)
    })

    const ship = (o: SupplierOrderView) => {
        setShipFor(o)
        setMethod('COURIER')
        setCarrier('')
        setTrackingNo('')
        setDriverName('')
        setDriverPhone('')
        setEta('')
        setShipTried(false)
    }

    /** 快递物流要承运商 + 运单号，自送要送货人 + 电话（2026-12-06）；预计送达两种都要。 */
    const methodMissing = method === 'COURIER'
        ? !carrier.trim() || !trackingNo.trim()
        : !driverName.trim() || !driverPhone.trim()

    const submitShip = () => {
        setShipTried(true)
        if (!shipFor || methodMissing || !eta) return
        const id = shipFor.id
        void run(async () => {
            await shipSupplierOrder(id, method === 'COURIER'
                ? { method, carrier: carrier.trim(), trackingNo: trackingNo.trim(), expectedArrivalDate: eta }
                : { method, driverName: driverName.trim(), driverPhone: driverPhone.trim(), expectedArrivalDate: eta })
            setShipFor(null)
            await load(page)
        })
    }

    /** 看图是预览，不是下载；弹层里的「下载」才用带 attachment 的 URL。 */
    const openPreview = (orderId: string, lineId: string, name: string, fileId: string) => {
        const kind = previewKindOf(name)
        if (!kind) return
        supplierOrderFilePreviewUrl(orderId, lineId, fileId)
            .then((u) => setPreview({ name, url: u.url, kind, orderId, lineId, fileId }))
            .catch((e) => setErr(errorText(t, e)))
    }

    /** 质检附件（2026-12-23：供应商能看全部、能下载） */
    const downloadQc = (orderId: string, attachmentId: string) => {
        supplierQcAttachmentUrl(orderId, attachmentId)
            .then((u) => window.location.assign(u.url))
            .catch((e) => setErr(errorText(t, e)))
    }

    const download = (orderId: string, lineId: string, fileId: string) => {
        supplierOrderFileUrl(orderId, lineId, fileId)
            .then((u) => window.location.assign(u.url))
            .catch((e) => setErr(errorText(t, e)))
    }

    return (
        <Page>
            <Hello title={t.supplier.orders.title} />
            {err && orders !== null && <Banner tone="wa" style={{ marginBottom: 14 }}>{err}</Banner>}
            {orders === null ? (
                <Card><CardBody><Pending err={err} onRetry={() => void load(page)} /></CardBody></Card>
            ) : orders.length === 0 ? (
                <Card><CardBody><Empty text={t.supplier.orders.empty} sub={t.supplier.orders.emptySub} /></CardBody></Card>
            ) : <>
            {orders.map((o) => {
                const p = prices[o.id]
                const lp = (lineId: string) => p?.lines.find((l) => l.lineId === lineId)
                const inFlow = IN_PRODUCTION_FLOW.includes(o.status)
                const unfinished = o.lines.filter((l) => l.status === 'PENDING' || l.status === 'IN_PRODUCTION').length
                const readyToShip = o.lines.filter((l) => l.status === 'PRODUCED').length
                const transit = inTransitLineIds(o.shipments)
                return (
                    <Card key={o.id} style={{ marginBottom: 16 }}>
                        <CardHead title={t.supplier.orders.cardTitle(shortId(o.id))} right={pill(supplierOrderSt(t)[o.status])} />
                        <CardBody>
                            <Fields>
                                <Fld k={t.supplier.orders.fldDue} v={o.supplierDueDate} mono />
                                <Fld k={t.supplier.orders.fldTotal} v={p ? `¥ ${M(p.total)}` : X} mono />
                                <Fld k={t.supplier.orders.fldAccepted} v={fmtDateTime(new Date(o.acceptedAt))} mono />
                                {/* 签过字就显示签字时间（开工、发出、合格之后也一样） */}
                                {o.status !== 'CANCELLED' && o.signedAt && (
                                    <Fld k={t.supplier.orders.fldSigned} v={fmtDateTime(new Date(o.signedAt))} mono />
                                )}
                                {/* 建了合同之后、没取消：能传扫描件，签了之后还能补传 */}
                                {o.status !== 'ACCEPTED' && o.status !== 'CANCELLED' && (
                                    <Fld k={t.supplier.orders.fldScan} v={
                                        <>
                                            {o.contractFiles.length
                                                ? o.contractFiles.map((f) => (
                                                    <div key={f.id} className="m">{f.originalFilename} · {fmtDateTime(new Date(f.completedAt))}</div>
                                                ))
                                                : <div>{t.supplier.orders.scanEmpty}</div>}
                                            {/* 每张卡片自己一个文件框，点按钮（label）直接选文件 */}
                                            <label className={o.contractFiles.length ? 'btn sm' : 'btn pri sm'}
                                                style={{ marginTop: 6, pointerEvents: busy ? 'none' : undefined, opacity: busy ? 0.6 : undefined }}>
                                                {o.contractFiles.length ? t.supplier.orders.scanMore : t.supplier.orders.scanUpload}
                                                <input type="file" style={{ display: 'none' }} disabled={busy}
                                                    onChange={(e) => uploadScan(o.id, e.target)} />
                                            </label>
                                        </>
                                    } />
                                )}
                                {o.shipments.length > 0 && (
                                    <Fld k={t.shipping.batches} v={o.shipments.map((b) => (
                                        <div key={b.id}>{shipmentText(t, b)}</div>
                                    ))} mono />
                                )}
                                {o.status === 'CANCELLED' && (
                                    <Fld k={t.supplier.orders.fldCancel} v={`${o.cancelReason ? cancelReason(t)[o.cancelReason] : X} · ${o.cancelledAt ? fmtDateTime(new Date(o.cancelledAt)) : X}`} />
                                )}
                            </Fields>
                        </CardBody>
                        <CardBody flush>
                            {/* stack：窄屏下每行变成一张竖排卡片（td 前面显示 data-label），桌面端不变 */}
                            <TableWrap className="stack">
                                <thead>
                                    <tr><th>{t.customer.orderDetail.colCode}</th><th>{t.common.table.name}</th><th>{t.supplier.hallDetail.colMaterialSurface}</th><th className="n">{t.customer.quotes.colQty}</th><th className="n">{t.supplier.hallDetail.colUnitPrice}</th><th className="n">{t.supplier.hallDetail.colSubtotal}</th><th>{t.supplier.hallDetail.colDrawing}</th><th>{t.customer.orderDetail.colProgress}</th><th>{t.qc.colRecord}</th></tr>
                                </thead>
                                <tbody>
                                    {o.lines.map((l) => (
                                        <tr key={l.id}>
                                            <td data-label={t.customer.orderDetail.colCode} className="m">{l.code}</td>
                                            <td data-label={t.common.table.name} className="t1">{l.partName}</td>
                                            <td data-label={t.supplier.hallDetail.colMaterialSurface}>{l.material || X}<div className="t2">{l.surfaceTreatment || X}</div></td>
                                            <td data-label={t.customer.quotes.colQty} className="n">{l.quantity}</td>
                                            <td data-label={t.supplier.hallDetail.colUnitPrice} className="n">{lp(l.id) ? M(lp(l.id)!.unitPriceCny) : X}</td>
                                            <td data-label={t.supplier.hallDetail.colSubtotal} className="n">{lp(l.id) ? M(lp(l.id)!.lineTotalCny) : X}</td>
                                            <td data-label={t.supplier.hallDetail.colDrawing}>
                                                {/* 取消的单不给图；已接 / 待签 / 已签都给 —— 签完才是最需要图纸的时候 */}
                                                {o.status !== 'CANCELLED' && l.files.length ? l.files.map((f) => (
                                                    <div key={f.id}>
                                                        {/* 能预览的（PDF / 图片）开预览；CAD 等格式浏览器渲染不了，点了直接下载 */}
                                                        <button className="btn qui sm" type="button"
                                                            title={previewKindOf(f.originalFilename) ? undefined : t.customer.partForm.previewUnsupported}
                                                            onClick={() => previewKindOf(f.originalFilename)
                                                                ? openPreview(o.id, l.id, f.originalFilename, f.id)
                                                                : download(o.id, l.id, f.id)}>
                                                            {f.originalFilename}
                                                        </button>
                                                    </div>
                                                )) : X}
                                            </td>
                                            <td data-label={t.customer.orderDetail.colProgress}>
                                                {/* 返工 / 重做拆出来的行没有价格 —— 成本供应商自担，合计不变 */}
                                                {l.status ? pill(linePill(t, l.status, transit.has(l.id))) : X}
                                                {l.replacesPartId && <div className="t2">{t.supplier.orders.reworkLine}</div>}
                                                {inFlow && l.status === 'PENDING' && (
                                                    <div><button className="btn qui sm" type="button" disabled={busy}
                                                        onClick={async () => { if (await askConfirm(t.supplier.orders.startConfirm)) act(() => startSupplierLine(o.id, l.id)) }}>{t.supplier.orders.start}</button></div>
                                                )}
                                                {inFlow && l.status === 'IN_PRODUCTION' && (
                                                    <div><button className="btn qui sm" type="button" disabled={busy}
                                                        onClick={async () => { if (await askConfirm(t.supplier.orders.producedConfirm)) act(() => producedSupplierLine(o.id, l.id)) }}>{t.supplier.orders.produced}</button></div>
                                                )}
                                            </td>
                                            <td data-label={t.qc.colRecord}>
                                                {(() => {
                                                    const r = o.qcRecords.find((x) => x.lineId === l.id)
                                                    return r ? <QcRecordView record={r} onDownload={(id) => downloadQc(o.id, id)} /> : X
                                                })()}
                                            </td>
                                        </tr>
                                    ))}
                                </tbody>
                            </TableWrap>
                        </CardBody>
                        {o.status === 'ACCEPTED' && (
                            <CardFoot
                                left={<span className="t2">{t.supplier.orders.awaitingContract}</span>}
                                right={<button className="btn" type="button" disabled={busy} onClick={() => withdraw(o)}>{t.supplier.orders.withdraw}</button>}
                            />
                        )}
                        {o.status === 'CONTRACT_PENDING' && (
                            <CardFoot
                                right={<button className="btn" type="button" disabled={busy} onClick={() => withdraw(o)}>{t.supplier.orders.withdraw}</button>}
                            />
                        )}
                        {inFlow && o.status !== 'FULFILLED' && (
                            <CardFoot
                                left={<span className="t2">
                                    {unfinished > 0
                                        ? t.supplier.orders.unfinished(unfinished)
                                        : readyToShip > 0
                                            ? t.supplier.orders.readyToShip(readyToShip)
                                            : t.supplier.orders.shipped}
                                </span>}
                                right={readyToShip > 0 && unfinished === 0
                                    ? <button className="btn pri" type="button" disabled={busy} onClick={() => ship(o)}>{t.supplier.orders.ship}</button>
                                    : undefined}
                            />
                        )}
                        {o.status === 'FULFILLED' && (
                            <CardFoot left={<span className="t2">{t.supplier.orders.allFulfilled}</span>} />
                        )}
                    </Card>
                )
            })}
            {/* 只有一页时分页不渲染，外面的卡片也别留一个空框 */}
            {total > 20 && <Card><Pagination page={page} pageSize={20} total={total}
                onChange={setPage} /></Card>}
            </>
        }
            {preview && (
                <FilePreviewModal name={preview.name} url={preview.url} kind={preview.kind}
                    onClose={() => setPreview(null)}
                    onDownload={() => download(preview.orderId, preview.lineId, preview.fileId)} />
            )}
            {shipFor && (
                <Modal title={t.shipping.supplierShipTitle} busy={busy} width={380} onClose={() => setShipFor(null)}
                    footer={
                        <>
                            <button className="btn" type="button" disabled={busy} onClick={() => setShipFor(null)}>{t.common.cancel}</button>
                            <button className="btn pri" type="button" disabled={busy} onClick={submitShip}>{t.shipping.supplierShipSubmit}</button>
                        </>
                    }>
                    <div className="t2" style={{ marginBottom: 8 }}>{t.supplier.orders.shipConfirm}</div>
                    <Field label={t.shipping.method} required>
                        <div className="seg">
                            <button type="button" className={method === 'COURIER' ? 'on' : ''}
                                onClick={() => setMethod('COURIER')}>{t.shipping.methodCourier}</button>
                            <button type="button" className={method === 'SELF' ? 'on' : ''}
                                onClick={() => setMethod('SELF')}>{t.shipping.methodSelf}</button>
                        </div>
                    </Field>
                    {method === 'COURIER' ? <>
                        <Field label={t.shipping.carrier} required>
                            <Input value={carrier} onChange={setCarrier} bad={shipTried && !carrier.trim()} />
                        </Field>
                        <Field label={t.shipping.trackingNo} required>
                            <Input value={trackingNo} onChange={setTrackingNo} bad={shipTried && !trackingNo.trim()} />
                        </Field>
                    </> : <>
                        <Field label={t.shipping.driverName} required>
                            <Input value={driverName} onChange={setDriverName} bad={shipTried && !driverName.trim()} />
                        </Field>
                        <Field label={t.shipping.driverPhone} required>
                            <Input value={driverPhone} onChange={setDriverPhone} bad={shipTried && !driverPhone.trim()} />
                        </Field>
                    </>}
                    <Field label={t.shipping.expectedArrival} required>
                        <DatePicker value={eta} min={localTodayISO()} onChange={setEta} />
                    </Field>
                    {shipTried && methodMissing && <div className="errmsg">{method === 'COURIER' ? t.shipping.needBoth : t.shipping.needSelf}</div>}
                    {shipTried && !methodMissing && !eta && <div className="errmsg">{t.shipping.needArrival}</div>}
                </Modal>
            )}
            {confirmDialog}
        </Page>
    )
}
