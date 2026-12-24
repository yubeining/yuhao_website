/**
 * 生产与质检（2026-09-20 拍板）。签完字之后的供应商订单都在这里。
 *
 * ★ 供应商只报「开工 / 完工」，不报件数；整单全部完工才能发到平台。
 * ★ 货到之后我们按<b>件数</b>判：合格 / 返工 / 报废，三个数之和必须等于该行件数。
 *   返工件和报废件从原行拆出来另开一行 —— 返工件供应商重做（不加钱），报废件等运营点「原厂重做」补料。
 * ★ 本轮只有「原厂重做」一种补料；换一家做、差价扣款还没做，不要在这里假装有。
 * ★ 有返工 / 报废时（2026-12-23）：那一类必须写原因、至少传一个附件（照片 / 标注图纸），见图 5。
 *   附件在判定之前先传上去，点 × 只是这次不带它；判完之后原因和附件挂在拆出来的那一行上（图 6）。
 */

import { usePageParam } from '../../components/usePageParam'
import { useCallback, useEffect, useState } from 'react'
import { useBusy } from '../../components/useBusy'
import { Banner, Card, CardBody, CardHead, Empty, Fields, Fld, Hello, Page, Pending, pill, TableWrap } from '../../components/ui'
import { errorText } from '../../i18n/errorText'
import { useI18n } from '../../i18n/I18nProvider'
import { fmtDateTime, X } from '../../lib/format'
import { listProduction, opsQcAttachmentUrl, qcLine, receiveShipment, remakeLine, uploadQcAttachment, type OpsLine, type OpsProductionOrder, type QcAttachmentView, type SupplierShipmentView } from '../../services'
import { QcRecordView } from '../../components/QcRecordView'
import { inTransitLineIds, linePill, shipmentHead, shipmentText, shortId, supplierOrderSt } from './dispatchStatus'
import { Pagination } from '../../components/Pagination'
import { useConfirm } from '../../components/ConfirmDialog'

/** 一行待质检的判定草稿：三个数，加上返工 / 报废的原因和已传上去的附件。按行 id 存着。 */
type Counts = {
    pass: string; rework: string; scrap: string
    reworkReason: string; scrapReason: string
    reworkFiles: QcAttachmentView[]; scrapFiles: QcAttachmentView[]
}
type Category = 'REWORK' | 'SCRAP'

const EMPTY: Counts = { pass: '', rework: '', scrap: '', reworkReason: '', scrapReason: '', reworkFiles: [], scrapFiles: [] }
const num = (v: string) => (v.trim() === '' ? 0 : Number(v))

export function OpsProductionPage() {
    const { t } = useI18n()
    const [askConfirm, confirmDialog] = useConfirm()
    const [orders, setOrders] = useState<OpsProductionOrder[] | null>(null)
    const [total, setTotal] = useState(0)
    const [page, setPage] = usePageParam()
    const [counts, setCounts] = useState<Record<string, Counts>>({})
    const [err, setErr] = useState<string | null>(null)
    const { busy, run } = useBusy((e) => setErr(errorText(t, e)))

    const load = useCallback(async (pageNo: number) => {
        try {
            const pg = await listProduction(pageNo, 20)
            setOrders(pg.items)
            setTotal(pg.total)
            setErr(null)
        } catch (e) {
            setErr(errorText(t, e))
        }
    }, [t])

    useEffect(() => { void load(page) }, [load, page])

    const act = (fn: () => Promise<unknown>) => run(async () => {
        await fn()
        await load(page)
    })

    const submitQc = async (orderId: string, line: OpsLine) => {
        const c = counts[line.id] ?? EMPTY
        const [pass, rework, scrap] = [num(c.pass), num(c.rework), num(c.scrap)]
        if (pass + rework + scrap !== line.quantity) {
            setErr(t.ops.production.sumMismatch(line.quantity, pass + rework + scrap))
            return
        }
        const reworkReason = c.reworkReason.trim()
        const scrapReason = c.scrapReason.trim()
        if ((rework > 0 && !reworkReason) || (scrap > 0 && !scrapReason)) {
            setErr(t.qc.needReason)
            return
        }
        if ((rework > 0 && !c.reworkFiles.length) || (scrap > 0 && !c.scrapFiles.length)) {
            setErr(t.qc.needFiles)
            return
        }
        if (rework + scrap > 0
            && !(await askConfirm(t.ops.production.confirmQc(pass, rework, scrap)))) {
            return
        }
        // 件数是 0 的那一类不带原因和附件（后端会拒）
        act(() => qcLine(orderId, line.id, {
            pass, rework, scrap,
            reworkReason: rework > 0 ? reworkReason : undefined,
            scrapReason: scrap > 0 ? scrapReason : undefined,
            reworkAttachmentIds: rework > 0 ? c.reworkFiles.map((f) => f.id) : [],
            scrapAttachmentIds: scrap > 0 ? c.scrapFiles.map((f) => f.id) : [],
        }).then(() => setCounts((prev) => ({ ...prev, [line.id]: EMPTY }))))
    }

    /** 选了文件马上传；传完放进这一类的附件列表。 */
    const upload = (orderId: string, lineId: string, category: Category, input: HTMLInputElement) => {
        const file = input.files?.[0]
        input.value = ''
        if (!file) return
        const k = category === 'REWORK' ? 'reworkFiles' : 'scrapFiles'
        void run(async () => {
            const f = await uploadQcAttachment(orderId, lineId, category, file)
            setCounts((prev) => {
                const cur = prev[lineId] ?? EMPTY
                return { ...prev, [lineId]: { ...cur, [k]: [...cur[k], f] } }
            })
            setErr(null)
        })
    }

    const dropFile = (lineId: string, category: Category, id: string) => {
        const k = category === 'REWORK' ? 'reworkFiles' : 'scrapFiles'
        setCounts((prev) => {
            const cur = prev[lineId] ?? EMPTY
            return { ...prev, [lineId]: { ...cur, [k]: cur[k].filter((f) => f.id !== id) } }
        })
    }

    const download = (orderId: string, attachmentId: string) => void run(async () => {
        window.location.assign((await opsQcAttachmentUrl(orderId, attachmentId)).url)
    })

    /** 运营点「已收到」（2026-12-06）：收到之后这一批的行才出现质检框。 */
    const receive = async (orderId: string, b: SupplierShipmentView) => {
        if (!(await askConfirm(t.ops.production.confirmReceive(shipmentHead(t, b))))) return
        act(() => receiveShipment(orderId, b.id))
    }

    const set = (lineId: string, k: 'pass' | 'rework' | 'scrap' | 'reworkReason' | 'scrapReason', v: string) =>
        setCounts((prev) => ({ ...prev, [lineId]: { ...(prev[lineId] ?? EMPTY), [k]: v } }))

    return (
        <Page>
            <Hello title={t.ops.production.title} sub={t.ops.production.sub} />
            {err && orders !== null && <Banner tone="wa" style={{ marginBottom: 14 }}>{err}</Banner>}
            {orders === null ? (
                <Card><CardBody><Pending err={err} onRetry={() => void load(page)} /></CardBody></Card>
            ) : orders.length === 0 ? (
                <Card><CardBody><Empty text={t.ops.production.empty} sub={t.ops.production.emptySub} /></CardBody></Card>
            ) : <>
            {orders.map((o) => {
                const transit = inTransitLineIds(o.shipments)
                return (
                <Card key={o.id} style={{ marginBottom: 16 }}>
                    <CardHead title={t.ops.production.cardTitle(shortId(o.id))} right={pill(supplierOrderSt(t)[o.status])} />
                    <CardBody>
                        <Fields>
                            <Fld k={t.ops.production.fldSupplier} v={o.supplierName || X} />
                            <Fld k={t.ops.production.fldOpsOrder} v={shortId(o.opsOrderId)} mono />
                            <Fld k={t.ops.production.fldDue} v={o.supplierDueDate} mono />
                            <Fld k={t.ops.production.fldSignedAt} v={o.signedAt ? fmtDateTime(new Date(o.signedAt)) : X} mono />
                            {/* 供应商每次发给平台的一批（2026-11-24），收货时按它核对；货到了点「已收到」（2026-12-06）。还没发过就不显示 */}
                            {o.shipments.length > 0 && (
                                <Fld k={t.shipping.batches} v={o.shipments.map((b) => (
                                    <div key={b.id}>
                                        {shipmentText(t, b)}
                                        {!b.receivedAt && (
                                            <>{' '}<button className="btn sm" type="button" disabled={busy}
                                                onClick={() => void receive(o.id, b)}>{t.ops.production.receive}</button></>
                                        )}
                                    </div>
                                ))} mono />
                            )}
                        </Fields>
                    </CardBody>
                    <CardBody flush>
                        <TableWrap>
                            <thead>
                                <tr><th>{t.customer.orderDetail.colCode}</th><th>{t.common.table.name}</th><th>{t.ops.production.colCustomer}</th><th className="n">{t.customer.quotes.colQty}</th><th>{t.customer.orderDetail.colProgress}</th><th>{t.ops.production.colQc}</th></tr>
                            </thead>
                            <tbody>
                                {o.lines.map((l) => {
                                    const c = counts[l.id] ?? EMPTY
                                    const inTransit = transit.has(l.id)
                                    const record = o.qcRecords.find((r) => r.lineId === l.id)
                                    /** 返工 / 报废件数不为 0 时出现对应的一组：原因（必填）+ 附件（至少一个） */
                                    const group = (category: Category) => {
                                        const rework = category === 'REWORK'
                                        const files = rework ? c.reworkFiles : c.scrapFiles
                                        return (
                                            <>
                                                <span className="qc-k">{rework ? t.qc.reworkReason : t.qc.scrapReason}<i>*</i></span>
                                                <textarea className="inp" rows={2} aria-label={rework ? t.qc.reworkReason : t.qc.scrapReason} value={rework ? c.reworkReason : c.scrapReason}
                                                    onChange={(e) => set(l.id, rework ? 'reworkReason' : 'scrapReason', e.target.value)} />
                                                <span className="qc-k">{rework ? t.qc.reworkFiles : t.qc.scrapFiles}<i>*</i></span>
                                                <div className="fcell">
                                                    {files.map((f) => (
                                                        <span key={f.id} className="fchip lg"><b>{f.originalFilename}</b>
                                                            <button className="fdel" type="button" aria-label={t.qc.remove(f.originalFilename)}
                                                                onClick={() => dropFile(l.id, category, f.id)}>×</button>
                                                        </span>
                                                    ))}
                                                    <label className="btn sm"
                                                        style={{ pointerEvents: busy ? 'none' : undefined, opacity: busy ? 0.6 : undefined }}>
                                                        {t.qc.upload}
                                                        <input type="file" style={{ display: 'none' }} disabled={busy}
                                                            onChange={(e) => upload(o.id, l.id, category, e.currentTarget)} />
                                                    </label>
                                                </div>
                                            </>
                                        )
                                    }
                                    return (
                                        <tr key={l.id}>
                                            <td className="m">{l.code}</td>
                                            <td className="t1">{l.partName}
                                                {l.replacesPartId && <div className="t2">{t.ops.production.reworkLine}</div>}
                                            </td>
                                            <td>{l.customerName || X}<div className="t2">{l.orderTitle || X}</div></td>
                                            <td className="n">{l.quantity}</td>
                                            <td>{l.status ? pill(linePill(t, l.status, inTransit)) : X}</td>
                                            <td>
                                                {l.status === 'QC_PENDING' && !inTransit && (
                                                    <div style={{ display: 'flex', gap: 6, alignItems: 'center', flexWrap: 'wrap' }}>
                                                        <input className="inp" style={{ width: 62 }} type="number" min={0} placeholder={t.ops.production.phPass}
                                                            value={c.pass} onChange={(e) => set(l.id, 'pass', e.target.value)} />
                                                        <input className="inp" style={{ width: 62 }} type="number" min={0} placeholder={t.ops.production.phRework}
                                                            value={c.rework} onChange={(e) => set(l.id, 'rework', e.target.value)} />
                                                        <input className="inp" style={{ width: 62 }} type="number" min={0} placeholder={t.ops.production.phScrap}
                                                            value={c.scrap} onChange={(e) => set(l.id, 'scrap', e.target.value)} />
                                                        <button className="btn pri sm" type="button" disabled={busy}
                                                            onClick={() => submitQc(o.id, l)}>{t.ops.production.submit}</button>
                                                    </div>
                                                )}
                                                {l.status === 'QC_PENDING' && !inTransit && (num(c.rework) > 0 || num(c.scrap) > 0) && (
                                                    <div className="qc-form">
                                                        {num(c.rework) > 0 && group('REWORK')}
                                                        {num(c.scrap) > 0 && group('SCRAP')}
                                                    </div>
                                                )}
                                                {record && <QcRecordView record={record} disabled={busy}
                                                    onDownload={(id) => download(o.id, id)} />}
                                                {l.status === 'SCRAPPED' && (l.supersededBy
                                                    ? <span className="t2">{t.ops.production.remade}</span>
                                                    : <button className="btn sm" type="button" disabled={busy}
                                                        onClick={() => act(() => remakeLine(o.id, l.id))}>{t.ops.production.remake}</button>)}
                                            </td>
                                        </tr>
                                    )
                                })}
                            </tbody>
                        </TableWrap>
                    </CardBody>
                </Card>
                )
            })}
            {/* 只有一页时分页不渲染，外面的卡片也别留一个空框 */}
            {total > 20 && <Card><Pagination page={page} pageSize={20} total={total}
                onChange={setPage} /></Card>}
            </>
        }
            {confirmDialog}
        </Page>
    )
}
