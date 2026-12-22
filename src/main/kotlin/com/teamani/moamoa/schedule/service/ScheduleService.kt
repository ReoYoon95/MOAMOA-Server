package com.teamani.moamoa.schedule.service

import com.teamani.moamoa.attendance.repository.AttendanceRepository
import com.teamani.moamoa.global.exception.ApiException
import com.teamani.moamoa.global.exception.ErrorCode
import com.teamani.moamoa.member.service.MemberService
import com.teamani.moamoa.schedule.dto.ScheduleCreateRequest
import com.teamani.moamoa.schedule.dto.ScheduleCreateResponse
import com.teamani.moamoa.schedule.dto.ScheduleDeleteResponse
import com.teamani.moamoa.schedule.dto.ScheduleDetailResponse
import com.teamani.moamoa.schedule.dto.ScheduleListResponse
import com.teamani.moamoa.schedule.dto.ScheduleSummaryResponse
import com.teamani.moamoa.schedule.dto.ScheduleUpdateRequest
import com.teamani.moamoa.schedule.entity.Schedule
import com.teamani.moamoa.schedule.repository.ScheduleRepository
import com.teamani.moamoa.schedule.repository.ScheduleResponseRepository
import com.teamani.moamoa.settlement.repository.SettlementRepository
import com.teamani.moamoa.vote.repository.VoteCandidateRepository
import com.teamani.moamoa.vote.repository.VoteSelectionRepository
import com.teamani.moamoa.vote.repository.VoteSubmissionRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset

@Service
class ScheduleService(
    private val scheduleRepository: ScheduleRepository,
    private val attendanceRepository: AttendanceRepository,
    private val voteCandidateRepository: VoteCandidateRepository,
    private val voteSelectionRepository: VoteSelectionRepository,
    private val voteSubmissionRepository: VoteSubmissionRepository,
    private val settlementRepository: SettlementRepository,
    private val memberService: MemberService,
    private val scheduleResponseRepository: ScheduleResponseRepository
) {

    @Transactional
    fun createSchedule(meetingId: Long, userId: Long, request: ScheduleCreateRequest): ScheduleCreateResponse {
        // 요청만으로 판단할 수 있는 오류(400)를 권한 검증보다 먼저 확인 (명세 공통 오류 순서)
        val startsAt = requireNotNull(request.startAt) { "시작 일시는 필수입니다." }
        validatePeriod(startsAt, request.endAt)
        validateResponseDeadline(startsAt, request.responseDeadlineAt)

        // 모임 없음·종료 404 → 구성원 아님·ADMIN 아님 403
        memberService.validateAdmin(meetingId, userId)

        val schedule = Schedule(
            meetingId = meetingId,
            title = requireNotNull(request.title) { "제목은 필수입니다." },
            description = request.description,
            startsAt = startsAt,
            endedAt = request.endAt,
            location = request.location,
            preparation = request.preparation,
            responseDeadlineAt = request.responseDeadlineAt
        )

        val savedSchedule = scheduleRepository.save(schedule)

        return ScheduleCreateResponse(
            scheduleId = checkNotNull(savedSchedule.id) { "일정 식별자가 생성되지 않았습니다." },
            title = savedSchedule.title,
            startAt = savedSchedule.startsAt.withOffsetSameInstant(KST)
        )
    }

    @Transactional(readOnly = true)
    fun getSchedules(meetingId: Long, userId: Long, from: LocalDate, to: LocalDate): ScheduleListResponse {
        // 요청만으로 판단할 수 있는 오류(400)를 권한 검증보다 먼저 확인 (명세 공통 오류 순서)
        if (from.isAfter(to)) {
            throw ApiException(ErrorCode.VALIDATION_ERROR, "조회 시작일은 종료일보다 이후일 수 없습니다.")
        }

        // 모임 없음·종료 404 → 구성원 아님 403
        memberService.validateMember(meetingId, userId)

        // from, to 모두 포함하도록 KST 기준 [from 00:00, to 다음 날 00:00) 범위와 겹치는 일정을 조회
        val schedules = scheduleRepository.findAllOverlapping(
            meetingId,
            from.atStartOfDay().atOffset(KST),
            to.plusDays(1).atStartOfDay().atOffset(KST)
        )

        return ScheduleListResponse(
            schedules = schedules.map { schedule ->
                ScheduleSummaryResponse(
                    scheduleId = checkNotNull(schedule.id) { "일정 식별자가 없습니다." },
                    title = schedule.title,
                    startAt = schedule.startsAt.withOffsetSameInstant(KST),
                    endAt = schedule.endedAt?.withOffsetSameInstant(KST),
                    location = schedule.location,
                    status = schedule.status
                )
            }
        )
    }

    @Transactional(readOnly = true)
    fun getSchedule(meetingId: Long, userId: Long, scheduleId: Long): ScheduleDetailResponse {
        // 모임 없음·종료 404 → 구성원 아님 403
        memberService.validateMember(meetingId, userId)

        val schedule = scheduleRepository.findByIdAndMeetingId(scheduleId, meetingId)
            ?: throw ApiException(ErrorCode.NOT_FOUND, "일정을 찾을 수 없습니다.")

        return toDetailResponse(schedule)
    }

    @Transactional
    fun updateSchedule(
        meetingId: Long,
        userId: Long,
        scheduleId: Long,
        request: ScheduleUpdateRequest
    ): ScheduleDetailResponse {
        // 모임 없음·종료 404 → 구성원 아님·ADMIN 아님 403
        memberService.validateAdmin(meetingId, userId)

        val schedule = scheduleRepository.findByIdAndMeetingId(scheduleId, meetingId)
            ?: throw ApiException(ErrorCode.NOT_FOUND, "일정을 찾을 수 없습니다.")

        // 시작 일시를 실제로 바꿀 때만 과거 여부 검증 (수정 화면 값을 모두 보내도 지난 일정의 다른 항목은 수정 가능)
        // 오프셋만 다르고 같은 시각일 수 있으므로 isEqual로 비교
        val newStartsAt = request.startAt?.orElse(null)
        if (newStartsAt != null && !newStartsAt.isEqual(schedule.startsAt) && newStartsAt.isBefore(OffsetDateTime.now())) {
            throw ApiException(ErrorCode.VALIDATION_ERROR, "시작 일시는 현재 시각 이후여야 합니다.")
        }

        // 한쪽만 보내도 수정 결과 기준으로 종료 일시가 시작 일시보다 이전이면 안 됨
        validatePeriod(
            newStartsAt ?: schedule.startsAt,
            if (request.endAt == null) schedule.endedAt else request.endAt.orElse(null)
        )

        // 응답 마감도 실제로 바꿀 때만 과거 여부 검증, 수정 결과 기준으로 시작 일시보다 뒤면 안 됨
        val newResponseDeadlineAt = request.responseDeadlineAt?.orElse(null)
        if (newResponseDeadlineAt != null && schedule.responseDeadlineAt?.isEqual(newResponseDeadlineAt) != true &&
            newResponseDeadlineAt.isBefore(OffsetDateTime.now())
        ) {
            throw ApiException(ErrorCode.VALIDATION_ERROR, "참석 응답 마감 일시는 현재 시각 이후여야 합니다.")
        }
        validateResponseDeadline(
            newStartsAt ?: schedule.startsAt,
            if (request.responseDeadlineAt == null) schedule.responseDeadlineAt else newResponseDeadlineAt
        )

        // 변경 감지(Dirty Checking)로 트랜잭션 종료 시 반영
        // 필수 항목의 null 전송은 DTO 검증에서 거부되므로 여기서는 값이 있거나 미전송인 경우만 남음
        schedule.update(
            request.title?.orElse(null),
            request.description,
            newStartsAt,
            request.endAt,
            request.location,
            request.preparation,
            request.responseDeadlineAt
        )

        return toDetailResponse(schedule)
    }

    @Transactional
    fun deleteSchedule(meetingId: Long, userId: Long, scheduleId: Long): ScheduleDeleteResponse {
        // 모임 없음·종료 404 → 구성원 아님·ADMIN 아님 403
        memberService.validateAdmin(meetingId, userId)

        // 투표 제출·확정과 같은 일정 잠금으로 조회해, 처리 중인 투표 응답이 삭제 뒤에 남지 않게 함
        val schedule = scheduleRepository.findByIdAndMeetingIdForUpdate(scheduleId, meetingId)
            ?: throw ApiException(ErrorCode.NOT_FOUND, "일정을 찾을 수 없습니다.")

        // 같은 트랜잭션에서 연결 기록을 먼저 정리 (출석·투표는 삭제, 정산은 납부 기록이라 연결만 해제)
        attendanceRepository.deleteAllByScheduleId(scheduleId)
        // 투표 선택 기록은 후보로 일정을 찾으므로 후보보다 먼저 삭제
        voteSelectionRepository.deleteAllByScheduleId(scheduleId)
        voteSubmissionRepository.deleteAllByScheduleId(scheduleId)
        voteCandidateRepository.deleteAllByScheduleId(scheduleId)
        scheduleResponseRepository.deleteAllByScheduleId(scheduleId)
        settlementRepository.clearScheduleId(scheduleId)
        scheduleRepository.delete(schedule)

        return ScheduleDeleteResponse(scheduleId = scheduleId)
    }

    // 생성·수정 공통: 종료 일시가 있으면 시작 일시보다 이전일 수 없음
    private fun validatePeriod(startsAt: OffsetDateTime, endedAt: OffsetDateTime?) {
        if (endedAt != null && endedAt.isBefore(startsAt)) {
            throw ApiException(ErrorCode.VALIDATION_ERROR, "종료 일시는 시작 일시 이후여야 합니다.")
        }
    }

    // 생성·수정 공통: 참석 응답 마감이 있으면 시작 일시보다 뒤일 수 없음 (같아도 됨)
    private fun validateResponseDeadline(startsAt: OffsetDateTime, responseDeadlineAt: OffsetDateTime?) {
        if (responseDeadlineAt != null && responseDeadlineAt.isAfter(startsAt)) {
            throw ApiException(ErrorCode.VALIDATION_ERROR, "참석 응답 마감 일시는 시작 일시 이전이어야 합니다.")
        }
    }

    private fun toDetailResponse(schedule: Schedule): ScheduleDetailResponse =
        ScheduleDetailResponse(
            scheduleId = checkNotNull(schedule.id) { "일정 식별자가 없습니다." },
            title = schedule.title,
            description = schedule.description,
            startAt = schedule.startsAt.withOffsetSameInstant(KST),
            endAt = schedule.endedAt?.withOffsetSameInstant(KST),
            location = schedule.location,
            preparation = schedule.preparation,
            responseDeadlineAt = schedule.responseDeadlineAt?.withOffsetSameInstant(KST),
            status = schedule.status
        )

    companion object {
        // API 명세상 응답 일시와 날짜 조회 기준은 KST(+09:00)
        private val KST: ZoneOffset = ZoneOffset.ofHours(9)
    }
}
