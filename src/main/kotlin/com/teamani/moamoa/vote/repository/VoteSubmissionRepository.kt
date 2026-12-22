package com.teamani.moamoa.vote.repository

import com.teamani.moamoa.vote.entity.VoteSubmission
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface VoteSubmissionRepository : JpaRepository<VoteSubmission, Long> {

    fun findAllByScheduleId(scheduleId: Long): List<VoteSubmission>

    fun findByScheduleIdAndMemberId(scheduleId: Long, memberId: Long): VoteSubmission?

    // 모임 탈퇴 시 구성원의 모든 제출 기록 일괄 삭제
    // 실행 전 변경을 반영하고 실행 후 비워 삭제된 엔티티가 남지 않게 함
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from VoteSubmission s where s.memberId = :memberId")
    fun deleteAllByMemberId(@Param("memberId") memberId: Long): Int

    // 일정 삭제 시 해당 일정의 제출 기록 일괄 삭제 (영속성 컨텍스트 동기화는 위와 같음)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from VoteSubmission s where s.scheduleId = :scheduleId")
    fun deleteAllByScheduleId(@Param("scheduleId") scheduleId: Long): Int
}
