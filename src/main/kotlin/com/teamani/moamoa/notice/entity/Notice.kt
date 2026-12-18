package com.teamani.moamoa.notice.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.OffsetDateTime

@Entity
@Table(name = "notice")
class Notice(
    // 공지가 속한 모임 ID
    @Column(nullable = false)
    val meetingId: Long,

    // 공지 작성자 구성원(member) ID
    @Column(nullable = false)
    val membersId: Long,

    // 공지 제목 (최대 50자)
    @Column(nullable = false, length = 50)
    var title: String,

    // 공지 본문 내용
    @Column(nullable = false, columnDefinition = "text")
    var content: String,

    // 등록 일시 (ISO-8601 기준)
    @Column(nullable = false, updatable = false)
    val createdAt: OffsetDateTime = OffsetDateTime.now(),

    // 공지 종료 일시 (ERD: ended_at, NULL 허용)
    @Column(nullable = true)
    var endedAt: OffsetDateTime? = null,

    // 고정 일시 (NULL이면 고정 아님, 모임마다 최대 1개)
    @Column(nullable = true)
    var pinnedAt: OffsetDateTime? = null,

    // 기본 키 (PK)
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null
) {

    // 전달된 값만 변경 (null이면 기존 값 유지)
    fun update(title: String?, content: String?) {
        title?.let { this.title = it }
        content?.let { this.content = it }
    }

    // 이미 고정된 공지는 고정 일시 유지
    fun pin() {
        if (pinnedAt == null) {
            pinnedAt = OffsetDateTime.now()
        }
    }

    fun unpin() {
        pinnedAt = null
    }
}
