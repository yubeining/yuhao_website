/**
 * 质检记录（2026-12-23）：返工 / 报废拆出来那一行的原因和附件。运营页和供应商页长得一样（图 6），
 * 只是下载走各自的接口，所以下载动作由调用方传进来。
 */

import { useI18n } from '../i18n/I18nProvider'
import type { QcRecord } from '../services'

export function QcRecordView({ record, onDownload, disabled }: {
    record: QcRecord
    onDownload: (attachmentId: string) => void
    disabled?: boolean
}) {
    const { t } = useI18n()
    return (
        <div className="qc-record">
            <div>{record.category === 'SCRAP' ? t.qc.scrap(record.reason) : t.qc.rework(record.reason)}</div>
            {record.attachments.length > 0 && (
                <div className="qc-record-files">
                    {record.attachments.map((a) => (
                        <button key={a.id} className="btn qui sm" type="button" disabled={disabled}
                            onClick={() => onDownload(a.id)}>{a.originalFilename}</button>
                    ))}
                </div>
            )}
        </div>
    )
}
