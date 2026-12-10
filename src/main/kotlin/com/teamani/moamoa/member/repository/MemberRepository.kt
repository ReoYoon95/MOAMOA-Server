package com.teamani.moamoa.member.repository

import com.teamani.moamoa.member.entity.Member
import com.teamani.moamoa.member.entity.MemberRole
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface MemberRepository : JpaRepository<Member, Long> {

    fun findByMeetingIdAndUserId(meetingId: Long, userId: Long): Member?

    // 구성원 식별자만 조회 (엔티티를 잠그기 전에 읽어 두면 잠근 뒤에도 예전 값이 남으므로, 잠글 대상을 정할 때 사용)
    @Query("select m.id from Member m where m.meetingId = :meetingId and m.userId = :userId")
    fun findIdByMeetingIdAndUserId(@Param("meetingId") meetingId: Long, @Param("userId") userId: Long): Long?

    // 모임 나가기와 구성원 기록 저장(공지 읽음 처리)을 구성원 단위로 직렬화 (트랜잭션이 끝날 때까지 같은 구성원의 다른 요청은 대기)
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from Member m where m.meetingId = :meetingId and m.userId = :userId")
    fun findByMeetingIdAndUserIdForUpdate(@Param("meetingId") meetingId: Long, @Param("userId") userId: Long): Member?

    // 출석 처리와 대상 구성원의 모임 나가기를 구성원 단위로 직렬화 (여러 명은 id 순서로 잠가 요청끼리 교착되지 않게 함)
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from Member m where m.meetingId = :meetingId and m.id in :ids order by m.id")
    fun findAllByMeetingIdAndIdInForUpdate(@Param("meetingId") meetingId: Long, @Param("ids") ids: Collection<Long>): List<Member>

    // 회원 탈퇴: 내 구성원 행을 모두 잠가 모임 나가기와 같은 기준으로 처리 (id 순서로 잠가 요청끼리 교착되지 않게 함)
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from Member m where m.userId = :userId order by m.id")
    fun findAllByUserIdForUpdate(@Param("userId") userId: Long): List<Member>

    // 정기 회비 청구 대상: 모임 나가기와 같은 구성원 잠금으로 조회해, 조회 직후 나간 구성원의 납부 항목이 생기지 않게 함
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from Member m where m.meetingId = :meetingId order by m.id")
    fun findAllByMeetingIdForUpdate(@Param("meetingId") meetingId: Long): List<Member>

    fun existsByMeetingIdAndUserId(meetingId: Long, userId: Long): Boolean

    fun findAllByUserIdOrderByIdAsc(userId: Long): List<Member>

    fun findAllByMeetingIdOrderByIdAsc(meetingId: Long): List<Member>

    fun countByMeetingId(meetingId: Long): Long

    // 모임별 구성원 수를 한 번의 집계 쿼리로 조회 (모임 수만큼 count 쿼리가 반복되는 N+1 방지)
    @Query(
        "select m.meetingId as meetingId, count(m) as memberCount " +
            "from Member m where m.meetingId in :meetingIds group by m.meetingId",
    )
    fun countGroupByMeetingIdIn(@Param("meetingIds") meetingIds: Collection<Long>): List<MeetingMemberCount>

    // 메인 관리자가 없는 모임마다 가장 먼저 들어온 부관리자(id가 가장 작은 ADMIN)를 메인 관리자로 바꿈
    // P1 이전에 만든 모임(관리자 1명이 ADMIN)을 보정하며, 메인 관리자가 이미 있는 모임은 건너뛰어 다시 실행해도 결과가 같음
    @Modifying
    @Query(
        "update Member m set m.role = :owner where m.id in (" +
            "select min(a.id) from Member a where a.role = :admin and not exists (" +
            "select o.id from Member o where o.meetingId = a.meetingId and o.role = :owner" +
            ") group by a.meetingId)",
    )
    fun promoteFirstAdminToOwnerWhereNoOwner(@Param("owner") owner: MemberRole, @Param("admin") admin: MemberRole): Int
}

// 모임별 구성원 수 집계 결과
interface MeetingMemberCount {
    val meetingId: Long
    val memberCount: Long
}
