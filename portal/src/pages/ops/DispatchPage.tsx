/**
 * 派单管理 —— 已确认报价的客户零件行（待派池）拆进生产订单，再到生产订单详情里派出去（2026-09-18 拍板）。
 *
 * ★ 一行可以拆给几张生产订单，但**一次拆完**：各份之和必须等于这一行的数量，不能先拆一部分放着。
 *   撤回也是整行一起撤（在生产订单详情里）。
 * ★ 一张生产订单整单交给一家；可以装多个客户订单的零件（D13）。
 * ★ 以前这一页是原型（目标价、合计金额都是编的公式），已换成真数据。对供价在生产订单详情里按各家折率看。
 */

import { useAutoClear } from '../../components/useAutoClear'
import { Fragment, useCallback, useEffect, useMemo, useState } from 'react'
import { useBusy } from '../../components/useBusy'
import { Link, useLocation, useNavigate, useSearchParams } from 'react-router-dom'
import { Input } from '../../components/form'
import {
    Banner, Card, CardBody, CardFoot, CardHead, Empty, Hello, Page, Pending, pill, TableWrap, Toast,
} from '../../components/ui'
import { errorText } from '../../i18n/errorText'
import { useI18n } from '../../i18n/I18nProvider'
import { fmtDate, fmtDateTime, X } from '../../lib/format'
import {
    allocateBatch, allocateLine, allocateOrder, createOpsDispatchOrder, dispatchPool, listOpsDispatchOrders,
    type OpsOrderSummary, type PoolFilter, type PoolLine,
} from '../../services'
import { FilterField } from './accounts/shared'
import { dispatchMode, opsOrderSt, shortId } from './dispatchStatus'
import { Pagination } from '../../components/Pagination'

/** 批量分配时「新建一张」的选项值，不会和生产订单 id（UUID）撞上 */
const NEW_ONE = 'new'

export function OpsDispatchPage() {
    const { t } = useI18n()
    const navigate = useNavigate()
    const location = useLocation()
    // ★ 两个列表的页码放在网址里（?pp=2&op=3），从生产订单详情返回时不丢，理由同报价列表
    const [params, setParams] = useSearchParams()
    const poolPage = Math.max(1, Number(params.get('pp')) || 1)
    const ordersPage = Math.max(1, Number(params.get('op')) || 1)
    const setPageParam = (key: 'pp' | 'op') => (p: number) => setParams((prev) => {
        const next = new URLSearchParams(prev)
        if (p > 1) next.set(key, String(p)); else next.delete(key)
        return next
    }, { replace: true })
    const setPoolPage = setPageParam('pp')
    const setOrdersPage = setPageParam('op')
    // ★ 待派列表筛选（2026-12-23）：已生效的条件也放在网址里（?fc=&fo=&fm=&fn=），从生产订单详情返回时不丢。
    //   两个下拉一选就生效；两个输入框回车 / 点「查询」才生效。条件一变就回第 1 页、清掉勾选。
    const fc = params.get('fc') ?? ''
    const fo = params.get('fo') ?? ''
    const fm = params.get('fm') ?? ''
    const fn = params.get('fn') ?? ''
    const filter = useMemo<PoolFilter>(() => ({ customerOrgId: fc, customerOrderId: fo, materialSurface: fm, code: fn }), [fc, fo, fm, fn])
    const filtering = !!(fc || fo || fm || fn)
    const [matDraft, setMatDraft] = useState(fm)
    const [codeDraft, setCodeDraft] = useState(fn)
    const applyFilter = (patch: Partial<Record<'fc' | 'fo' | 'fm' | 'fn', string>>) => setParams((prev) => {
        const next = new URLSearchParams(prev)
        for (const [k, v] of Object.entries(patch)) if (v) next.set(k, v); else next.delete(k)
        next.delete('pp')
        return next
    }, { replace: true })
    const query = () => applyFilter({ fm: matDraft.trim(), fn: codeDraft.trim() })
    const [pool, setPool] = useState<PoolLine[] | null>(null)
    // 下拉选项：不带条件的待派列表（前 200 行）里出现过的客户和客户订单
    const [optionLines, setOptionLines] = useState<PoolLine[]>([])
    const [poolTotal, setPoolTotal] = useState(0)
    const [orders, setOrders] = useState<OpsOrderSummary[] | null>(null)
    const [ordersTotal, setOrdersTotal] = useState(0)
    // 拆单时要把行分给「组装中」的生产订单 —— 这个列表要全量，不能被分页切掉
    const [assembling, setAssembling] = useState<OpsOrderSummary[]>([])
    const [picking, setPicking] = useState<PoolLine | null>(null)
    const [split, setSplit] = useState<Record<string, string>>({})
    // 批量分配（2026-12-06）：勾选的行只在当前这一页有效，翻页就清掉；整单分配不受分页限制
    const [selected, setSelected] = useState<Set<string>>(new Set())
    const [batch, setBatch] = useState<{ lineIds: string[] } | { customerOrderId: string; title: string } | null>(null)
    /** 批量放进哪一张：生产订单 id，或 NEW_ONE = 新建一张；空 = 还没选 */
    const [target, setTarget] = useState('')
    const [err, setErr] = useState<string | null>(null)
    const [ok, setOk] = useState<string | null>(null)
    useAutoClear(ok, () => setOk(null))
    // 刚分配进去、还没派给供应商的生产订单（2026-12-02：业务方以为分配就是派出了）。
    // 不自动消失：里面有「去派出」链接，要留给人点；离开这一页就没了。
    const [justAllocated, setJustAllocated] = useState<string[] | null>(null)
    const { busy, run: runBusy } = useBusy((e) => setErr(errorText(t, e)))

    const load = useCallback(async (poolPageNo: number, ordersPageNo: number) => {
        try {
            const [p, o, a, opts] = await Promise.all([
                dispatchPool(poolPageNo, 20, filter),
                listOpsDispatchOrders(undefined, ordersPageNo, 20),
                listOpsDispatchOrders('ASSEMBLING', 1, 200),
                dispatchPool(1, 200),
            ])
            setPool(p.items)
            setOptionLines(opts.items)
            setPoolTotal(p.total)
            setOrders(o.items)
            setOrdersTotal(o.total)
            setAssembling(a.items)
            setErr(null)   // 重新加载成功就收起之前的错误横幅
        } catch (e) {
            setErr(errorText(t, e))
        }
    }, [t, filter])

    useEffect(() => { void load(poolPage, ordersPage) }, [load, poolPage, ordersPage])

    const run = (fn: () => Promise<void>) => runBusy(async () => {
        await fn()
        setErr(null)
    })

    const create = () => run(async () => {
        const o = await createOpsDispatchOrder()
        await load(poolPage, ordersPage)
        setOk(t.ops.dispatchPage.created(shortId(o.id)))
    })

    const startPick = (l: PoolLine) => {
        setPicking(l)
        setBatch(null)
        setSplit({})
        setOk(null)
    }

    useEffect(() => { setSelected(new Set()) }, [poolPage, filter])
    // 分走一批后当前页可能整页空了（比如在最后一页整单分配）：退到还有行的最后一页，别显示「没有待派的零件」
    useEffect(() => {
        if (pool && pool.length === 0 && poolTotal > 0 && poolPage > 1) setPoolPage(Math.ceil(poolTotal / 20))
    }, [pool, poolTotal, poolPage])

    const customerOptions = [...new Map(optionLines.map((l) => [l.customerOrgId, l.customerName ?? X])).entries()]
    const orderOptions = [...new Map(optionLines
        .filter((l) => !fc || l.customerOrgId === fc)
        .map((l) => [l.customerOrderId, l.orderTitle || t.common.untitledOrder])).entries()]

    const toggle = (id: string) => setSelected((prev) => {
        const next = new Set(prev)
        if (next.has(id)) next.delete(id); else next.add(id)
        return next
    })

    const startBatch = (b: NonNullable<typeof batch>) => {
        setBatch(b)
        setPicking(null)
        setTarget('')
        setOk(null)
    }

    const confirmBatch = () => {
        if (!batch) return
        if (!target) return setErr(t.ops.dispatchPage.errPickTarget)
        const into = target === NEW_ONE ? undefined : target
        void run(async () => {
            const res = 'lineIds' in batch
                ? await allocateBatch(batch.lineIds, into)
                : await allocateOrder(batch.customerOrderId, into)
            setJustAllocated([res.opsOrderId])
            setBatch(null)
            setSelected(new Set())
            await load(poolPage, ordersPage)
        })
    }

    const parts = Object.entries(split)
        .map(([opsOrderId, raw]) => ({ opsOrderId, quantity: Number(raw.trim()) }))
        .filter((p) => p.quantity > 0)
    const badInput = Object.values(split).some((raw) => raw.trim() !== '' && (!/^\d+$/.test(raw.trim())))
    const sum = parts.reduce((a, p) => a + p.quantity, 0)

    const allocate = () => {
        if (!picking) return
        if (badInput || !parts.length) return setErr(t.ops.dispatchPage.errInteger)
        if (sum !== picking.quantity) return setErr(t.ops.dispatchPage.errSplitMismatch(picking.quantity, sum))
        void run(async () => {
            await allocateLine(picking.customerOrderPartId, parts)
            setJustAllocated(parts.map((p) => p.opsOrderId))
            setPicking(null)
            await load(poolPage, ordersPage)
        })
    }

    return (
        <Page>
            <Hello title={t.ops.dispatchPage.title} right={<button className="btn pri" type="button" disabled={busy} onClick={() => void create()}>{t.ops.dispatchPage.newOpsOrder}</button>} />
            {err && pool !== null && orders !== null && <Banner tone="wa" style={{ marginBottom: 14 }}>{err}</Banner>}
            {ok && <Toast>{ok}</Toast>}
            {justAllocated && (
                <div className="nextstep">
                    <span className="msg">{t.ops.dispatchPage.allocatedNotDispatched(justAllocated.length)}</span>
                    {justAllocated.map((id) => (
                        <Link key={id} to={`/ops/dispatch/${id}`} state={{ back: location.pathname + location.search }}>
                            <span className="id">{shortId(id)}</span> {t.ops.dispatchPage.goDispatch}
                        </Link>
                    ))}
                    <button className="x" type="button" aria-label={t.ops.dispatchPage.closeHint}
                        onClick={() => setJustAllocated(null)}>×</button>
                </div>
            )}

            <Card style={{ marginBottom: 16 }}>
                {/* 勾选后的操作放在卡片头右侧：不另起一行，免得表格整体下移、下一次勾选点空 */}
                <CardHead title={t.ops.dispatchPage.poolTitle} rid={pool ? t.ops.dispatchPage.poolCount(poolTotal) : undefined}
                    right={pool && selected.size > 0 ? (
                        <span className="selbar">
                            <span>{t.ops.dispatchPage.selected(selected.size)}</span>
                            <button className="btn pri sm" type="button"
                                onClick={() => startBatch({ lineIds: pool.filter((l) => selected.has(l.customerOrderPartId)).map((l) => l.customerOrderPartId) })}>
                                {t.ops.dispatchPage.batchAllocate}</button>
                            <button className="btn sm" type="button" onClick={() => setSelected(new Set())}>{t.ops.dispatchPage.clearSelection}</button>
                        </span>
                    ) : undefined} />
                <CardBody>
                    <div className="fbar">
                        <FilterField label={t.ops.dispatchPage.filterCustomer}>
                            {/* 换客户时清掉客户订单：别的客户的订单留着只会筛出空表 */}
                            <select className="inp" value={fc} onChange={(e) => applyFilter({ fc: e.target.value, fo: '' })} style={{ width: 200 }}>
                                <option value="">{t.ops.dispatchPage.filterAll}</option>
                                {customerOptions.map(([id, name]) => <option key={id} value={id}>{name}</option>)}
                            </select>
                        </FilterField>
                        <FilterField label={t.ops.dispatchPage.filterOrder}>
                            <select className="inp" value={fo} onChange={(e) => applyFilter({ fo: e.target.value })} style={{ width: 200 }}>
                                <option value="">{t.ops.dispatchPage.filterAll}</option>
                                {orderOptions.map(([id, title]) => <option key={id} value={id}>{title}</option>)}
                            </select>
                        </FilterField>
                        <FilterField label={t.ops.dispatchPage.colMaterialSurface}>
                            <Input value={matDraft} onChange={setMatDraft} onEnter={query} style={{ width: 180 }} />
                        </FilterField>
                        <FilterField label={t.ops.dispatchPage.filterCode}>
                            <Input value={codeDraft} onChange={setCodeDraft} onEnter={query} style={{ width: 160 }} />
                        </FilterField>
                        <button className="btn pri" type="button" onClick={query}>{t.ops.dispatchPage.filterQuery}</button>
                    </div>
                </CardBody>
                {pool === null ? (
                    <CardBody><Pending err={err} onRetry={() => void load(poolPage, ordersPage)} /></CardBody>
                ) : pool.length ? (
                    <CardBody flush>
                        <TableWrap>
                            <thead>
                                <tr>
                                    <th style={{ width: 32 }} /><th>{t.customer.orderDetail.colCode}</th><th>{t.common.table.name}</th><th>{t.ops.dispatchPage.colMaterialSurface}</th>
                                    <th className="n">{t.customer.quotes.colQty}</th><th className="n">{t.ops.dispatchPage.colSubmitted}</th><th />
                                </tr>
                            </thead>
                            <tbody>
                                {pool.map((l, i) => (
                                    <Fragment key={l.customerOrderPartId}>
                                    {/* 待派池按客户订单提交时间排，同一张单的行挨在一起：每张单前面一行标题 + 整单分配 */}
                                    {(i === 0 || pool[i - 1].customerOrderId !== l.customerOrderId) && (
                                        <tr className="grp">
                                            <td colSpan={6}>
                                                <span className="t1">{l.customerName ?? X}</span>
                                                <span className="t2"> · {l.orderTitle || t.common.untitledOrder}</span>
                                            </td>
                                            <td style={{ textAlign: 'right' }}>
                                                <button className="btn sm" type="button"
                                                    onClick={() => startBatch({ customerOrderId: l.customerOrderId, title: l.orderTitle || t.common.untitledOrder })}>
                                                    {t.ops.dispatchPage.wholeOrder}</button>
                                            </td>
                                        </tr>
                                    )}
                                    <tr>
                                        <td><input type="checkbox" aria-label={t.ops.dispatchPage.selectRow}
                                            checked={selected.has(l.customerOrderPartId)} onChange={() => toggle(l.customerOrderPartId)} /></td>
                                        <td className="m">{l.code}</td>
                                        <td>{l.partName}</td>
                                        <td>{l.material || X}<div className="t2">{l.surfaceTreatment || X}</div></td>
                                        <td className="n">{l.quantity}</td>
                                        <td className="n">{l.submittedAt ? fmtDate(new Date(l.submittedAt)) : X}</td>
                                        <td style={{ textAlign: 'right' }}>
                                            <button className="btn sm" type="button" onClick={() => startPick(l)}>{t.ops.dispatchPage.allocate}</button>
                                        </td>
                                    </tr>
                                    </Fragment>
                                ))}
                            </tbody>
                        </TableWrap>
                        <Pagination page={poolPage} pageSize={20} total={poolTotal}
                            onChange={setPoolPage} />
                    </CardBody>
                ) : (
                    <CardBody>{filtering
                        ? <Empty text={t.ops.dispatchPage.noMatch} sub={t.ops.dispatchPage.noMatchSub} />
                        : <Empty text={t.ops.dispatchPage.poolEmpty} sub={t.ops.dispatchPage.poolEmptySub} />}</CardBody>
                )}
            </Card>

            {picking && (
                <Card style={{ marginBottom: 16 }}>
                    <CardHead title={t.ops.dispatchPage.pickTitle(picking.code, picking.partName, picking.quantity)} />
                    <CardBody>
                        {assembling.length ? (
                            <TableWrap>
                                <thead><tr><th>{t.ops.dispatchPage.colOpsOrder}</th><th className="n">{t.ops.dispatchPage.colExistingLines}</th><th>{t.ops.dispatchPage.colSplitQty}</th></tr></thead>
                                <tbody>
                                    {assembling.map((o) => (
                                        <tr key={o.id}>
                                            <td className="m">{shortId(o.id)}</td>
                                            <td className="n">{o.lineCount}</td>
                                            <td>
                                                <Input value={split[o.id] ?? ''} placeholder={t.ops.dispatchPage.unitPieces} style={{ width: 90 }}
                                                    onChange={(v) => setSplit((s) => ({ ...s, [o.id]: v }))} />
                                            </td>
                                        </tr>
                                    ))}
                                </tbody>
                            </TableWrap>
                        ) : (
                            <Empty text={t.ops.dispatchPage.noAssembling} sub={t.ops.dispatchPage.noAssemblingSub} />
                        )}
                        <div className="t2" style={{ marginTop: 8 }}>
                            {t.ops.dispatchPage.splitNote(picking.quantity, sum)}
                        </div>
                    </CardBody>
                    <CardFoot
                        left={<button className="btn" type="button" onClick={() => setPicking(null)}>{t.ops.dispatchPage.cancel}</button>}
                        right={<button className="btn pri" type="button" disabled={busy || !assembling.length} onClick={allocate}>{t.ops.dispatchPage.confirmAllocate}</button>}
                    />
                </Card>
            )}

            {batch && (
                <Card style={{ marginBottom: 16 }}>
                    <CardHead title={'lineIds' in batch ? t.ops.dispatchPage.batchTitle(batch.lineIds.length) : t.ops.dispatchPage.wholeOrderTitle(batch.title)} />
                    <CardBody>
                        <TableWrap>
                            <thead><tr><th style={{ width: 32 }} /><th>{t.ops.dispatchPage.colOpsOrder}</th><th className="n">{t.ops.dispatchPage.colExistingLines}</th></tr></thead>
                            <tbody>
                                {assembling.map((o) => (
                                    <tr key={o.id} onClick={() => setTarget(o.id)} style={{ cursor: 'pointer' }}>
                                        <td><input type="radio" name="batch-target" checked={target === o.id} onChange={() => setTarget(o.id)} /></td>
                                        <td className="m">{shortId(o.id)}</td>
                                        <td className="n">{o.lineCount}</td>
                                    </tr>
                                ))}
                                <tr onClick={() => setTarget(NEW_ONE)} style={{ cursor: 'pointer' }}>
                                    <td><input type="radio" name="batch-target" checked={target === NEW_ONE} onChange={() => setTarget(NEW_ONE)} /></td>
                                    <td colSpan={2}>{t.ops.dispatchPage.newOpsOrderOption}</td>
                                </tr>
                            </tbody>
                        </TableWrap>
                        <div className="t2" style={{ marginTop: 8 }}>{t.ops.dispatchPage.batchNote}</div>
                    </CardBody>
                    <CardFoot
                        left={<button className="btn" type="button" onClick={() => setBatch(null)}>{t.ops.dispatchPage.cancel}</button>}
                        right={<button className="btn pri" type="button" disabled={busy} onClick={confirmBatch}>{t.ops.dispatchPage.confirmAllocate}</button>}
                    />
                </Card>
            )}

            <Card>
                <CardHead title={t.ops.dispatchPage.ordersTitle} rid={orders ? t.ops.dispatchPage.orderCount(ordersTotal) : undefined} />
                {orders === null ? (
                    <CardBody><Pending err={err} onRetry={() => void load(poolPage, ordersPage)} /></CardBody>
                ) : orders.length ? (
                    <CardBody flush>
                        <TableWrap>
                            <thead>
                                <tr>
                                    <th>{t.ops.dispatchPage.colNo}</th><th>{t.common.table.status}</th><th>{t.ops.dispatchPage.colMode}</th><th className="n">{t.ops.dispatchPage.colLines}</th><th className="n">{t.ops.dispatchPage.colPieces}</th>
                                    <th className="n">{t.ops.dispatchPage.colCustomers}</th><th className="n">{t.ops.dispatchPage.colSupplierDue}</th><th>{t.ops.dispatchPage.colAcceptedBy}</th><th className="n">{t.ops.dispatchPage.colBuilt}</th>
                                </tr>
                            </thead>
                            <tbody>
                                {orders.map((o) => (
                                    <tr className="clk" key={o.id} onClick={() => navigate(`/ops/dispatch/${o.id}`, { state: { back: location.pathname + location.search } })}>
                                        <td className="m">{shortId(o.id)}</td>
                                        <td>{pill(opsOrderSt(t)[o.status])}</td>
                                        <td>{o.status !== 'ASSEMBLING' && o.dispatchMode ? dispatchMode(t)[o.dispatchMode] : X}</td>
                                        <td className="n">{o.lineCount}</td>
                                        <td className="n">{o.totalQuantity}</td>
                                        <td className="n">{o.customerCount}</td>
                                        <td className="n">{o.status !== 'ASSEMBLING' && o.supplierDueDate ? o.supplierDueDate : X}</td>
                                        <td>{o.acceptedSupplierName ?? X}</td>
                                        <td className="n">{fmtDateTime(new Date(o.createdAt))}</td>
                                    </tr>
                                ))}
                            </tbody>
                        </TableWrap>
                        <Pagination page={ordersPage} pageSize={20} total={ordersTotal}
                            onChange={setOrdersPage} />
                    </CardBody>
                ) : (
                    <CardBody><Empty text={t.ops.dispatchPage.ordersEmpty} /></CardBody>
                )}
            </Card>
        </Page>
    )
}
