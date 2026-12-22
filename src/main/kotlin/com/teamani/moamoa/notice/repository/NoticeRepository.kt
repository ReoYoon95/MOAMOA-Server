package com.teamani.moamoa.notice.repository

import com.teamani.moamoa.notice.entity.Notice
import jakarta.persistence.LockModeType
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query

interface NoticeRepository : JpaRepository<Notice, Long> {
    // 특정 모임의 공지 목록을 페이징하여 조회 (명세 3-2: 고정 공지 먼저, 그다음 최신순)
    // 고정 여부를 CASE로 정렬: pinned_at DESC만 쓰면 PostgreSQL은 NULL(고정 아님)을 맨 앞에 둠
    @Query(
        "select n from Notice n where n.meetingId = :meetingId " +
            "order by case when n.pinnedAt is null then 1 else 0 end, n.createdAt desc, n.id desc",
        countQuery = "select count(n) from Notice n where n.meetingId = :meetingId"
    )
    fun findAllByMeetingId(meetingId: Long, pageable: Pageable): Page<Notice>

    // 모임의 고정 공지 잠금 조회 (모임당 최대 1개)
    // 같은 공지를 수정·삭제 중이면 끝난 뒤의 값을 읽어, 고정을 해제할 때 수정 내용을 이전 값으로 덮어쓰지 않게 함
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select n from Notice n where n.meetingId = :meetingId and n.pinnedAt is not null")
    fun findPinnedByMeetingIdForUpdate(meetingId: Long): List<Notice>

    // 같은 공지의 읽음 처리·삭제를 직렬화 (트랜잭션이 끝날 때까지 같은 공지의 다른 요청은 대기)
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select n from Notice n where n.id = :id and n.meetingId = :meetingId")
    fun findByIdAndMeetingIdForUpdate(id: Long, meetingId: Long): Notice?
}
