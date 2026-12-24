-- 质检原因和附件（2026-12-23 需求方拍板，见 changelog/2026-12-23_feedback-1204-answers）：
--
--   * 一行里有返工或报废时必须写原因，返工、报废各一条；原因写在质检时拆出来的那一行上（合格的那一行不写）。
--   * 附件（照片 / 标注图纸）：返工件数 > 0 时至少一个返工附件，报废同样。运营上传；供应商能看、能下载。
--   * 下载审计和随货文件那张一样：谁 / 何时 / 哪个文件 / 哪张单 / trace id，不存 IP（2026-09-10 拍板）。
--
-- 归属：domain/order，挂在 supplier_order / supplier_order_part 下（裸 uuid，不建外键，CLAUDE.md §4）。
-- 只加列（可空）、加表 —— 回滚到旧版本时旧代码不认识它们，照常运行。

ALTER TABLE supplier_order_part ADD COLUMN IF NOT EXISTS qc_reason text;

CREATE TABLE IF NOT EXISTS qc_attachment (
    id                              uuid        PRIMARY KEY,
    supplier_order_id               uuid        NOT NULL,
    supplier_org_id                 uuid        NOT NULL,   -- 冗余，供应商侧按它过滤（§3 铁律 2）
    source_supplier_order_part_id   uuid        NOT NULL,   -- 上传时判的是哪一行
    supplier_order_part_id          uuid,                   -- 提交质检后挂到拆出来的那一行；提交前为空
    category                        text        NOT NULL,
    storage_key                     text        NOT NULL,
    original_filename               text        NOT NULL,
    declared_content_type           text,
    detected_type                   text,
    size_bytes                      bigint,
    upload_status                   text        NOT NULL,
    uploaded_by_ops_user_id         uuid        NOT NULL,
    completed_at                    timestamptz,
    created_at                      timestamptz NOT NULL DEFAULT now(),
    updated_at                      timestamptz NOT NULL DEFAULT now(),
    version                         bigint      NOT NULL DEFAULT 0,
    CONSTRAINT qc_attachment_category_chk CHECK (category IN ('REWORK', 'SCRAP')),
    CONSTRAINT qc_attachment_status_chk CHECK (upload_status IN ('PENDING', 'COMPLETED', 'REJECTED'))
);
CREATE UNIQUE INDEX IF NOT EXISTS qc_attachment_storage_key_uk ON qc_attachment (storage_key);
CREATE INDEX IF NOT EXISTS qc_attachment_order_idx ON qc_attachment (supplier_order_id);

CREATE TABLE IF NOT EXISTS qc_attachment_access_log (
    id                  bigserial   PRIMARY KEY,
    attachment_id       uuid        NOT NULL,
    supplier_order_id   uuid        NOT NULL,
    supplier_org_id     uuid        NOT NULL,
    accessor_user_id    uuid        NOT NULL,
    accessor_party_type text        NOT NULL,
    accessor_org_id     uuid,
    trace_id            text,
    accessed_at         timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT qc_attachment_access_log_party_chk CHECK (accessor_party_type IN ('OPERATOR', 'SUPPLIER'))
);
CREATE INDEX IF NOT EXISTS qc_attachment_access_log_attachment_idx
    ON qc_attachment_access_log (attachment_id, accessed_at DESC);
CREATE INDEX IF NOT EXISTS qc_attachment_access_log_order_idx ON qc_attachment_access_log (supplier_order_id);
