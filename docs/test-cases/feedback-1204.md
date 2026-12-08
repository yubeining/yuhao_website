# 测试用例 — 12-4 反馈：自送发货（#9）、运营「已收到」（#10）、批量 / 整单分配（#12）（2026-12-08）

功能提交 `24972ff`。需求与拍板见 `changelog/2026-12-06_feedback-1204/1-requirement.md`。

「覆盖」一列：
- **IT-P** = `backend/src/test/java/com/mfg/domain/order/ProductionFlowIT.java` 的方法
- **IT-D** = `backend/src/test/java/com/mfg/domain/order/DispatchFlowIT.java` 的方法
- **SQL** = 在临时库上跑真实迁移文件验证（IT 用 JPA 建表、不跑迁移，库级约束和回填只能这样验）
- **人工** = 本地浏览器实测（仓库没有 e2e 框架），截图在需求方桌面「12-4反馈-本地走查截图」
- 标 ★ 的是 2026-12-08 补测新加的（原来是缺口）

## #9 自送发货：POST /supplier/orders/{id}/ship

| # | 用例名称 | 操作 | 预期结果 | 优先级 | 类型 | 覆盖 |
|---|---|---|---|---|---|---|
| 1 | should_record_courier_batch_when_carrier_and_tracking_given | 快递 + 承运商 + 单号 + 预计送达 | 200；批次记方式、单号、日期、行 | P0 | 功能 | IT-P supplierShipNeedsCarrierAndTrackingAndKeepsEveryBatch |
| 2 | should_record_self_batch_when_driver_and_phone_given | 自送 + 送货人 + 电话（带首尾空格） | 200；去空格；承运商为空 | P0 | 功能 | IT-P selfDeliveryNeedsDriverAndOpsReceivesEachBatchOnce |
| 3 | should_reject_when_courier_fields_blank | 承运商或单号为空 / 空格 | 400 `production.ship_courier_fields` | P0 | 参数校验 | IT-P supplierShipNeeds… |
| 4 | should_reject_when_self_fields_blank | 送货人或电话为空 / 空格 | 400 `production.ship_self_fields` | P0 | 参数校验 | IT-P selfDelivery… |
| 5 | should_reject_when_arrival_date_missing | 不填预计送达 | 400 | P0 | 参数校验 | IT-P supplierShipNeeds… |
| 6 | should_reject_when_method_unknown | method=PIGEON | 400 `production.ship_method_invalid` | P1 | 参数校验 | ★ IT-P shipChecksMethodArrivalWindowAndFieldLengths |
| 7 | should_reject_when_arrival_in_past | 5 天前 / UTC 前天 | 400 `production.arrival_in_past` | P0 | 边界 | IT-P selfDelivery…；★ shipChecks… |
| 8 | should_accept_when_arrival_is_today | UTC 今天 | 200 | P1 | 边界 | ★ IT-P shipChecks… |
| 9 | should_accept_when_arrival_is_yesterday | UTC 昨天（容一天） | 200 | P1 | 边界 | ★ IT-P shipChecks… |
| 10 | should_reject_when_fields_too_long | 送货人 101 字 / 电话 51 字；100 / 50 字通过 | 400，不留批次；上限值 200 | P2 | 参数校验 | ★ IT-P shipChecks… |
| 11 | should_keep_every_batch_when_shipped_twice | 返工后再发第二批 | 两批都在，各记各的行 | P1 | 功能 | IT-P supplierShipNeeds… |
| 12 | should_return_404_when_other_supplier_ships | 别家供应商发货 | 404 | P0 | 安全 | IT-P otherPartiesCannotTouchTheOrder |
| 13 | should_hide_driver_info_from_customer | 自送后客户查订单 | 响应里没有送货人、电话、driver、expectedArrival | P0 | 安全 | ★ IT-P theCustomerNeverSeesHowTheSupplierShipped |
| 14 | should_switch_fields_and_grey_past_days_in_ship_modal | 弹框切换方式、开日历 | 字段跟着换；过去日期置灰；日历不被弹框挡住 | P1 | 功能 | 人工 图1–2 |

## #10 运营「已收到」：POST /ops/supplier-orders/{id}/shipments/{sid}/receive + 质检

| # | 用例名称 | 操作 | 预期结果 | 优先级 | 类型 | 覆盖 |
|---|---|---|---|---|---|---|
| 1 | should_set_received_at_when_ops_receives | 运营点收到 | 200；receivedAt 有值 | P0 | 功能 | IT-P selfDelivery… |
| 2 | should_return_409_when_received_twice | 再点一次 | 409 `production.already_received` | P0 | 状态流转 | IT-P selfDelivery… |
| 3 | should_return_404_when_shipment_missing | 随机批次 id | 404 | P1 | 异常 | IT-P selfDelivery… |
| 4 | should_return_404_when_shipment_belongs_to_other_order | A 单路径 + B 单批次 | 404；B 单批次仍未收、仍不能质检 | P0 | 安全 | ★ IT-P receivingAShipmentThroughAnotherOrdersPathIsNotFound |
| 5 | should_return_403_when_supplier_receives | 供应商调收货 | 403 | P0 | 安全 | IT-P selfDelivery… |
| 6 | should_return_409_when_qc_before_receipt | 没收到就质检 | 409 `production.not_received` | P0 | 状态流转 | IT-P theOrderRunsFromStartToQcPassed；★ receivingAShipment… |
| 7 | should_allow_qc_when_received | 收到后质检 | 200 | P0 | 状态流转 | IT-P selfDelivery… |
| 8 | should_show_received_time_not_receiver_to_supplier | 供应商查单 | 有 receivedAt；没有 receivedBy | P1 | 安全 | IT-P selfDelivery… |
| 9 | should_require_receipt_for_rework_batch | 返工件第二批 | 也要单独收到才能质检 | P1 | 状态流转 | IT-P supplierShipNeeds…（经 receiveAll） |
| 10 | should_backfill_old_batches_as_received | 迁移前已有批次 → 跑迁移 | method=COURIER；received_at = shipped_at；重跑迁移无害 | P0 | 兼容 | ★ SQL（见下） |
| 11 | should_accept_v1_insert_after_migration | 回滚窗口里旧代码按老字段写入 | 写得进；method 默认 COURIER；received_at 为空（需运营点一次） | P1 | 兼容 | ★ SQL |
| 12 | should_enforce_method_fields_in_db | 库里直接写 SELF 无送货人 / COURIER 无单号 | 违反 `supplier_shipment_method_chk` | P1 | 数据验证 | ★ SQL |
| 13 | should_succeed_once_when_two_ops_receive_at_once | 两个运营并发点同一批（3 轮） | 每轮只成功一次 | P2 | 边界 | ★ IT-P twoOperatorsReceivingTheSameShipmentAtOnceOnlyOneWins |
| 14 | should_hide_qc_inputs_until_received | 运营生产页 | 运输中无质检框；点收到确认后出现 | P0 | 功能 | 人工 图4–6 |

## #12 批量 / 整单分配：POST /ops/dispatch/allocate-batch、/allocate-order

| # | 用例名称 | 操作 | 预期结果 | 优先级 | 类型 | 覆盖 |
|---|---|---|---|---|---|---|
| 1 | should_put_lines_into_existing_order_when_target_given | 2 行 + 组装中的单 | 都进去，按整行数量 | P0 | 功能 | IT-D batchAllocationPutsWholeLinesIntoOneOrderAllOrNothing |
| 2 | should_create_order_when_no_target | 不给 opsOrderId | 新建组装中的单 | P0 | 功能 | IT-D batchAllocation… |
| 3 | should_reject_all_when_one_line_allocated | 其中一行已分过 | 409 `dispatch.line_allocated`；什么都不写 | P0 | 异常 | IT-D batchAllocation… |
| 4 | should_reject_when_list_empty | 空列表 | 400 | P0 | 参数校验 | IT-D batchAllocation… |
| 5 | should_reject_when_line_duplicated | 同一行两次 | 400 `dispatch.duplicate_line` | P1 | 参数校验 | IT-D batchAllocation… |
| 6 | should_return_404_when_line_missing | 随机行 id | 404 | P1 | 异常 | IT-D batchAllocation… |
| 7 | should_return_409_when_target_not_assembling | 目标单已派出 | 409 `dispatch.ops_order_not_assembling` | P0 | 状态流转 | IT-D batchAllocation… |
| 8 | should_reject_when_more_than_100_lines | 101 个 id | 400 | P1 | 边界 | ★ IT-D batchAndWholeOrderAllocationGuards |
| 9 | should_allocate_all_open_lines_of_order | 整单分配 | 该单没分的行全放进去 | P0 | 功能 | IT-D batchAllocation… |
| 10 | should_return_409_when_nothing_left | 整单已全分 | 409 `dispatch.nothing_to_allocate` | P1 | 异常 | IT-D batchAllocation… |
| 11 | should_take_only_open_lines_when_some_allocated | 先分走 1 行再整单 | 只带剩下 2 行（7 件） | P1 | 功能 | ★ IT-D wholeOrderAllocationOnlyTakesTheLinesStillOpen |
| 12 | should_reject_whole_order_over_100_lines | 101 行的单整单分配 | 400 `dispatch.batch_too_large`；一行不动 | P2 | 边界 | ★ IT-D wholeOrderAllocationRefusesMoreThanTheBatchLimit |
| 13 | should_return_409_when_order_not_confirmed | 已提交未确认的单：整单 / 批量 | 409 `dispatch.order_not_confirmed` | P1 | 状态流转 | ★ IT-D batchAndWholeOrderAllocationGuards |
| 14 | should_return_404_when_order_missing | 随机订单 id；缺 customerOrderId → 400 | 404 / 400 | P1 | 异常 | ★ IT-D batchAndWholeOrderAllocationGuards |
| 15 | should_return_403_for_supplier_and_customer | 供应商 / 客户调两个接口 | 403；行还在池里 | P0 | 安全 | ★ IT-D batchAndWholeOrderAllocationGuards |
| 16 | should_allocate_once_when_two_batches_race | 两个运营并发批量分同一行（10 轮） | 一个 200 一个 409；只分出一次 | P1 | 边界 | ★ IT-D twoBatchAllocationsOfTheSameLineAtOnceOnlyOneWins |
| 17 | should_tick_and_allocate_in_ui | 勾 3 行 → 批量分配 → 新建一张 | 3 行 34 件进新单；勾选时表格不跳 | P1 | 功能 | 人工 图7–9 |
| 18 | should_clear_ticks_when_page_changes | 第 1 页勾 2 行 → 翻到第 2 页 | 勾选清空，选择栏消失 | P1 | 功能 | ★ 人工（26 行两页） |
| 19 | should_include_other_pages_in_whole_order | 第 2 页点整单分配 | 25 行 325 件全进去（含第 1 页 19 行） | P1 | 功能 | ★ 人工 |
| 20 | should_fall_back_to_last_page_when_current_page_emptied | 在最后一页整单分配后该页空了 | 自动回到还有行的页，不显示「没有待派的零件」 | P1 | 功能 | ★ 人工 图11（补测发现的 bug，已修） |

## SQL 验证步骤（#10 第 10–12 条）

临时库 `mfg_bfcheck`：跑到 `2026-12-06_01` 之前的全部迁移 → 按旧结构插一条批次 → 跑 `2026-12-06_01` 两次 → 查回填 → 按旧结构再插一条 → 插两条违反约束的 → 跑完后面的迁移。全部符合预期。

## 统计

- 48 条：P0 23 / P1 22 / P2 3。
- 覆盖：IT 39 条，SQL 3 条，人工 6 条。
- 没有自动化、只靠人工的：#9-14、#10-14、#12-17～20（页面交互，仓库没有 e2e 框架）。
