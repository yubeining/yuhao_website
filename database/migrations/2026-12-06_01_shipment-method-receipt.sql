-- 供应商发给平台：自送 + 预计送达 + 运营确认收到（2026-12-06 需求方拍板，见 changelog/2026-12-06_feedback-1204）：
--
--   * 发货方式两种：COURIER（快递物流，承运商 + 运单号）/ SELF（自送，送货人 + 电话）。
--     承运商 / 运单号因此改成可空，由 CHECK 按方式约束。
--   * 预计送达日期：新发货必填（controller 校验），旧行没有，所以列可空。
--   * 运营点「已收到」才能质检：按批次记收货时间和操作人。
--
-- 归属：domain/order。只加列、放宽 NOT NULL、加一条旧行都满足的 CHECK —— 旧版本代码不填 method 时落默认 COURIER，
-- 且照旧写承运商 + 运单号，面对新 schema 照常运行，无需扩展-收缩。

ALTER TABLE supplier_shipment ADD COLUMN IF NOT EXISTS method text NOT NULL DEFAULT 'COURIER';
ALTER TABLE supplier_shipment ADD COLUMN IF NOT EXISTS driver_name text;
ALTER TABLE supplier_shipment ADD COLUMN IF NOT EXISTS driver_phone text;
ALTER TABLE supplier_shipment ADD COLUMN IF NOT EXISTS expected_arrival_date date;
ALTER TABLE supplier_shipment ADD COLUMN IF NOT EXISTS received_at timestamptz;
ALTER TABLE supplier_shipment ADD COLUMN IF NOT EXISTS received_by_ops_user_id uuid;

ALTER TABLE supplier_shipment ALTER COLUMN carrier DROP NOT NULL;
ALTER TABLE supplier_shipment ALTER COLUMN tracking_no DROP NOT NULL;

ALTER TABLE supplier_shipment DROP CONSTRAINT IF EXISTS supplier_shipment_method_chk;
ALTER TABLE supplier_shipment ADD CONSTRAINT supplier_shipment_method_chk CHECK (
    (method = 'COURIER' AND carrier IS NOT NULL AND tracking_no IS NOT NULL)
    OR (method = 'SELF' AND driver_name IS NOT NULL AND driver_phone IS NOT NULL));

-- 上线前已发出的批次一律视为已收到，在途订单的质检流程不变（方案默认 9，需求方随方案批准）。
UPDATE supplier_shipment SET received_at = shipped_at WHERE received_at IS NULL;
