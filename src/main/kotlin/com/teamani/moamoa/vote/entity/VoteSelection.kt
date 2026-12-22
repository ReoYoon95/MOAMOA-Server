package com.teamani.moamoa.vote.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint

// 구성원이 가능하다고 고른 후보 (고르지 않은 후보는 행 없음)
@Entity
@Table(
    name = "vote_selection",
    uniqueConstraints = [
        // 같은 구성원이 같은 후보를 중복 저장하지 않도록 방지 (동시 제출 대비)
        UniqueConstraint(
            name = VoteSelection.UK_CANDIDATE_ID_MEMBER_ID,
            columnNames = ["candidate_id", "member_id"]
        ),
    ],
)
class VoteSelection(
    // 고른 후보 ID (vote_candidate PK)
    @Column(nullable = false)
    val candidateId: Long,

    // 고른 구성원 ID (member PK)
    @Column(nullable = false)
    val memberId: Long,

    // 기본 키 (PK)
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null
) {

    companion object {
        // 동시 제출 충돌 판별에 사용하는 unique 제약 이름
        const val UK_CANDIDATE_ID_MEMBER_ID = "uk_vote_selection_candidate_id_member_id"
    }
}
