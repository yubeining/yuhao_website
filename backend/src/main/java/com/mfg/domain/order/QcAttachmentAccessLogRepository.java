package com.mfg.domain.order;

import org.springframework.data.jpa.repository.JpaRepository;

/** 质检附件下载审计。只增不改。 */
interface QcAttachmentAccessLogRepository extends JpaRepository<QcAttachmentAccessLog, Long> {
}
