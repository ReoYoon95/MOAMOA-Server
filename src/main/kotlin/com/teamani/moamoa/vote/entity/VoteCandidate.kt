package com.teamani.moamoa.vote.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.time.OffsetDateTime

// 투표 후보 시간 (일정마다 후보 시간 하나당 한 행, 투표를 만든 구성원과 무관하게 유지)
@Entity
@Table(
    name = "vote_candidate",
    uniqueConstraints = [
        // 같은 일정에 같은 후보 시간 중복 저장 방지
        UniqueConstraint(
            name = "uk_vote_candidate_schedule_id_meeting_time",
            columnNames = ["schedule_id", "meeting_time"]
        ),
    ],
)
class VoteCandidate(
    // 투표 대상 일정 ID
    @Column(nullable = false)
    val scheduleId: Long,

    // 후보 시간
    @Column(nullable = false)
    val meetingTime: OffsetDateTime,

    // 기본 키 (PK)
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null
)
