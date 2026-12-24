-- 合同改成上传扫描件（2026-12-23 需求方拍板，见 changelog/2026-12-23_feedback-1204-answers）：
--
--   * 纸质合同线下签，运营或供应商上传扫描件；第一个上传完成的文件就算签。一张单可以传多个。
--   * 只有运营能下载、能删除。删除是软删（deleted_at / deleted_by_user_id），审计还能查到删了什么。
--   * 下载审计和随货文件那张一样：谁 / 何时 / 哪个文件 / 哪张单 / trace id，不存 IP（2026-09-10 拍板）。
--
-- 归属：domain/order，挂在 supplier_order 下（裸 uuid，不建外键，CLAUDE.md §4）。
-- 只加表，不删不改 —— 回滚到旧版本时旧代码不认识这两张表，照常运行。

CREATE TABLE IF NOT EXISTS supplier_order_contract_file (
    id                     uuid        PRIMARY KEY,
    supplier_order_id      uuid        NOT NULL,
    supplier_org_id        uuid        NOT NULL,   -- 冗余，按供应商过滤（§3 铁律 2）
    storage_key            text        NOT NULL,
    original_filename      text        NOT NULL,
    declared_content_type  text,
    detected_type          text,
    size_bytes             bigint,
    upload_status          text        NOT NULL,
    uploaded_by_user_id    uuid        NOT NULL,
    uploaded_by_party      text        NOT NULL,
    completed_at           timestamptz,
    deleted_at             timestamptz,
    deleted_by_user_id     uuid,
    created_at             timestamptz NOT NULL DEFAULT now(),
    updated_at             timestamptz NOT NULL DEFAULT now(),
    version                bigint      NOT NULL DEFAULT 0,
    CONSTRAINT supplier_order_contract_file_status_chk CHECK (upload_status IN ('PENDING', 'COMPLETED', 'REJECTED')),
    CONSTRAINT supplier_order_contract_file_party_chk CHECK (uploaded_by_party IN ('OPS', 'SUPPLIER'))
);
CREATE UNIQUE INDEX IF NOT EXISTS supplier_order_contract_file_storage_key_uk
    ON supplier_order_contract_file (storage_key);
CREATE INDEX IF NOT EXISTS supplier_order_contract_file_order_idx
    ON supplier_order_contract_file (supplier_order_id);

CREATE TABLE IF NOT EXISTS supplier_order_contract_file_access_log (
    id                  bigserial   PRIMARY KEY,
    file_id             uuid        NOT NULL,
    supplier_order_id   uuid        NOT NULL,
    supplier_org_id     uuid        NOT NULL,
    accessor_user_id    uuid        NOT NULL,
    accessor_party_type text        NOT NULL,
    accessor_org_id     uuid,
    trace_id            text,
    accessed_at         timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT supplier_order_contract_file_access_log_party_chk CHECK (accessor_party_type IN ('OPERATOR'))
);
CREATE INDEX IF NOT EXISTS supplier_order_contract_file_access_log_file_idx
    ON supplier_order_contract_file_access_log (file_id, accessed_at DESC);
CREATE INDEX IF NOT EXISTS supplier_order_contract_file_access_log_order_idx
    ON supplier_order_contract_file_access_log (supplier_order_id);
