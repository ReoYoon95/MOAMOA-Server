package com.teamani.moamoa.schedule.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.OffsetDateTime
import java.util.Optional

@Entity
@Table(name = "schedule")
class Schedule(
    // 일정이 속한 모임 ID
    @Column(nullable = false)
    val meetingId: Long,

    // 일정명 (최대 50자)
    @Column(nullable = false, length = 50)
    var title: String,

    // 일정 설명 (API 명세상 선택 값이라 NULL 허용)
    @Column(nullable = true, columnDefinition = "text")
    var description: String? = null,

    // 시작 일시 (ERD: starts_at, API: startAt)
    @Column(nullable = false)
    var startsAt: OffsetDateTime,

    // 종료 일시 (ERD: ended_at, API: endAt, NULL 허용)
    @Column(nullable = true)
    var endedAt: OffsetDateTime? = null,

    // 장소 (API 명세상 선택 값이라 NULL 허용)
    @Column(nullable = true)
    var location: String? = null,

    // 준비물 (선택)
    @Column(nullable = true)
    var preparation: String? = null,

    // 참석 응답 마감 일시 (없으면 시작 일시까지 응답 가능)
    @Column(nullable = true)
    var responseDeadlineAt: OffsetDateTime? = null,

    // 투표 마감 일시 (투표로 만든 일정만, 그 외 NULL)
    @Column(nullable = true)
    val voteDeadlineAt: OffsetDateTime? = null,

    // 일정 상태
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: ScheduleStatus = ScheduleStatus.SCHEDULED,

    // 생성 일시
    @Column(nullable = false, updatable = false)
    val createdAt: OffsetDateTime = OffsetDateTime.now(),

    // 기본 키 (PK)
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null
) {

    // 전달된 값만 변경 (null이면 기존 값 유지, 선택 항목은 Optional.empty면 값 비움)
    fun update(
        title: String?,
        description: Optional<String>?,
        startsAt: OffsetDateTime?,
        endedAt: Optional<OffsetDateTime>?,
        location: Optional<String>?,
        preparation: Optional<String>?,
        responseDeadlineAt: Optional<OffsetDateTime>?
    ) {
        title?.let { this.title = it }
        description?.let { this.description = it.orElse(null) }
        startsAt?.let { this.startsAt = it }
        endedAt?.let { this.endedAt = it.orElse(null) }
        location?.let { this.location = it.orElse(null) }
        preparation?.let { this.preparation = it.orElse(null) }
        responseDeadlineAt?.let { this.responseDeadlineAt = it.orElse(null) }
    }

    // 실제로 적용되는 참석 응답 마감 (마감을 정하지 않았으면 시작 일시)
    fun effectiveResponseDeadline(): OffsetDateTime = responseDeadlineAt ?: startsAt
}
