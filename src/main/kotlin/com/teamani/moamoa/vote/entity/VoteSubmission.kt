package com.teamani.moamoa.vote.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.time.OffsetDateTime

// 구성원의 투표 제출 기록 (일정마다 구성원 한 명당 하나, "가능한 시간 없음" 제출도 포함)
@Entity
@Table(
    name = "vote_submission",
    uniqueConstraints = [
        // 같은 구성원의 제출 기록 중복 저장 방지 (동시 제출 대비)
        UniqueConstraint(
            name = VoteSubmission.UK_SCHEDULE_ID_MEMBER_ID,
            columnNames = ["schedule_id", "member_id"]
        ),
    ],
)
class VoteSubmission(
    // 투표 대상 일정 ID
    @Column(nullable = false)
    val scheduleId: Long,

    // 제출한 구성원 ID (member PK)
    @Column(nullable = false)
    val memberId: Long,

    // 마지막 제출 일시
    @Column(nullable = false)
    var submittedAt: OffsetDateTime,

    // 기본 키 (PK)
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null
) {

    // 다시 제출한 일시 반영
    fun resubmit(submittedAt: OffsetDateTime) {
        this.submittedAt = submittedAt
    }

    companion object {
        // 동시 제출 충돌 판별에 사용하는 unique 제약 이름
        const val UK_SCHEDULE_ID_MEMBER_ID = "uk_vote_submission_schedule_id_member_id"
    }
}
