package com.teamani.moamoa.vote.repository

import com.teamani.moamoa.vote.entity.VoteCandidate
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface VoteCandidateRepository : JpaRepository<VoteCandidate, Long> {

    fun findAllByScheduleId(scheduleId: Long): List<VoteCandidate>

    // 일정 삭제 시 해당 일정의 후보 일괄 삭제 (선택 기록이 후보로 일정을 찾으므로 선택 기록 삭제 뒤 실행)
    // 실행 전 변경을 반영하고 실행 후 비워 삭제된 엔티티가 남지 않게 함
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from VoteCandidate c where c.scheduleId = :scheduleId")
    fun deleteAllByScheduleId(@Param("scheduleId") scheduleId: Long): Int
}
