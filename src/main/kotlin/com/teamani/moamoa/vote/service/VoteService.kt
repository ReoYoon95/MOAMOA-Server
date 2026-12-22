package com.teamani.moamoa.vote.service

import com.teamani.moamoa.global.exception.ApiException
import com.teamani.moamoa.global.exception.ErrorCode
import com.teamani.moamoa.member.repository.MemberRepository
import com.teamani.moamoa.member.service.MemberService
import com.teamani.moamoa.schedule.entity.Schedule
import com.teamani.moamoa.schedule.entity.ScheduleStatus
import com.teamani.moamoa.schedule.repository.ScheduleRepository
import com.teamani.moamoa.user.entity.ProfileColor
import com.teamani.moamoa.user.repository.AppUserRepository
import com.teamani.moamoa.vote.dto.MyVoteSubmitRequest
import com.teamani.moamoa.vote.dto.MyVoteSubmitResponse
import com.teamani.moamoa.vote.dto.VoteCandidateResponse
import com.teamani.moamoa.vote.dto.VoteConfirmRequest
import com.teamani.moamoa.vote.dto.VoteConfirmResponse
import com.teamani.moamoa.vote.dto.VoteCreateRequest
import com.teamani.moamoa.vote.dto.VoteCreateResponse
import com.teamani.moamoa.vote.dto.VoteDetailResponse
import com.teamani.moamoa.vote.dto.VoteMemberResponse
import com.teamani.moamoa.vote.dto.VoteParticipationResponse
import com.teamani.moamoa.vote.entity.VoteCandidate
import com.teamani.moamoa.vote.entity.VoteSelection
import com.teamani.moamoa.vote.entity.VoteSubmission
import com.teamani.moamoa.vote.repository.VoteCandidateRepository
import com.teamani.moamoa.vote.repository.VoteSelectionRepository
import com.teamani.moamoa.vote.repository.VoteSubmissionRepository
import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.OffsetDateTime
import java.time.ZoneOffset

@Service
class VoteService(
    private val memberService: MemberService,
    private val memberRepository: MemberRepository,
    private val scheduleRepository: ScheduleRepository,
    private val voteCandidateRepository: VoteCandidateRepository,
    private val voteSelectionRepository: VoteSelectionRepository,
    private val voteSubmissionRepository: VoteSubmissionRepository,
    private val appUserRepository: AppUserRepository
) {

    @Transactional
    fun createVote(meetingId: Long, userId: Long, request: VoteCreateRequest): VoteCreateResponse {
        memberService.validateAdmin(meetingId, userId)

        val meetingTimes = requireNotNull(request.meetingTimes) { "후보 시간은 1개 이상이어야 합니다." }
            .map { requireNotNull(it) { "후보 시간은 null일 수 없습니다." } }
            .sortedBy { it.toInstant() }
        validateNoDuplicate(meetingTimes)
        val voteDeadlineAt = requireNotNull(request.voteDeadlineAt) { "투표 마감 일시는 필수입니다." }

        // 일정 시작 일시가 NOT NULL이라 가장 이른 후보 시간을 임시 저장 (null 허용 반영 후 null로 변경)
        val schedule = scheduleRepository.save(
            Schedule(
                meetingId = meetingId,
                title = requireNotNull(request.title) { "투표 제목은 필수입니다." },
                startsAt = meetingTimes.first(),
                voteDeadlineAt = voteDeadlineAt,
                status = ScheduleStatus.VOTING
            )
        )
        val scheduleId = checkNotNull(schedule.id) { "일정 식별자가 생성되지 않았습니다." }

        // 후보는 일정에 딸린 행으로 저장해, 투표를 만든 구성원이 나가도 유지
        voteCandidateRepository.saveAll(meetingTimes.map { VoteCandidate(scheduleId = scheduleId, meetingTime = it) })

        return VoteCreateResponse(
            scheduleId = scheduleId,
            title = schedule.title,
            voteDeadlineAt = voteDeadlineAt.withOffsetSameInstant(KST),
            meetingTimes = meetingTimes.map { it.withOffsetSameInstant(KST) }
        )
    }

    @Transactional(readOnly = true)
    fun getVote(meetingId: Long, userId: Long, scheduleId: Long): VoteDetailResponse {
        val me = memberService.validateMember(meetingId, userId)
        val myMemberId = checkNotNull(me.id) { "구성원 식별자가 없습니다." }
        val schedule = findSchedule(meetingId, scheduleId)
        val candidates = findCandidates(scheduleId)
        val voteDeadlineAt = voteDeadlineOf(schedule)

        val selections = voteSelectionRepository.findAllByScheduleId(scheduleId)
        val availableCounts = selections.groupingBy { it.candidateId }.eachCount()
        val mySelectedCandidateIds = selections.filter { it.memberId == myMemberId }.map { it.candidateId }.toSet()
        // "가능한 시간 없음" 제출도 제출 기록이 있으므로 응답한 구성원으로 집계
        val respondedMemberIds = voteSubmissionRepository.findAllByScheduleId(scheduleId).map { it.memberId }.toSet()

        return VoteDetailResponse(
            scheduleId = scheduleId,
            title = schedule.title,
            status = schedule.status,
            voteDeadlineAt = voteDeadlineAt.withOffsetSameInstant(KST),
            votingOpen = isVotingOpen(schedule, voteDeadlineAt),
            memberCount = memberRepository.countByMeetingId(meetingId),
            respondedCount = respondedMemberIds.size.toLong(),
            myResponded = myMemberId in respondedMemberIds,
            // 아무도 고르지 않은 후보도 0명으로 포함
            candidates = candidates.map { candidate ->
                val candidateId = checkNotNull(candidate.id) { "후보 식별자가 없습니다." }
                VoteCandidateResponse(
                    meetingTime = candidate.meetingTime.withOffsetSameInstant(KST),
                    availableCount = (availableCounts[candidateId] ?: 0).toLong(),
                    selectedByMe = candidateId in mySelectedCandidateIds
                )
            }
        )
    }

    @Transactional
    fun submitMyVote(
        meetingId: Long,
        userId: Long,
        scheduleId: Long,
        request: MyVoteSubmitRequest
    ): MyVoteSubmitResponse {
        // 요청한 구성원을 잠가, 제출 중에 모임을 나가 투표 응답이 남는 일을 막음 (잠금 순서: 구성원 → 일정)
        val me = memberService.validateMemberForUpdate(meetingId, userId)
        val myMemberId = checkNotNull(me.id) { "구성원 식별자가 없습니다." }
        val schedule = findScheduleForUpdate(meetingId, scheduleId)
        val candidates = findCandidates(scheduleId)
        val voteDeadlineAt = voteDeadlineOf(schedule)

        // 마감 이후이거나 VOTING이 아니면 기존 선택 유지
        if (schedule.status != ScheduleStatus.VOTING) {
            throw ApiException(ErrorCode.UNPROCESSABLE_ENTITY, "진행 중인 투표가 아닙니다.")
        }
        if (!OffsetDateTime.now().isBefore(voteDeadlineAt)) {
            throw ApiException(ErrorCode.UNPROCESSABLE_ENTITY, "투표가 마감되었습니다.")
        }

        val meetingTimes = requireNotNull(request.meetingTimes) { "선택한 후보 시간 목록은 필수입니다." }
            .map { requireNotNull(it) { "후보 시간은 null일 수 없습니다." } }
        validateNoDuplicate(meetingTimes)
        val selectedTimes = meetingTimes.map { it.toInstant() }.toSet()
        val selectedCandidates = candidates.filter { it.meetingTime.toInstant() in selectedTimes }
        if (selectedCandidates.size != selectedTimes.size) {
            throw ApiException(ErrorCode.VALIDATION_ERROR, "후보에 없는 시간이 포함되어 있습니다.")
        }

        // 기존 선택을 지우고 고른 후보만 다시 저장, 제출 기록은 마지막 제출 일시로 갱신
        val submittedAt = OffsetDateTime.now()
        voteSelectionRepository.deleteAllByScheduleIdAndMemberId(scheduleId, myMemberId)
        try {
            voteSelectionRepository.saveAllAndFlush(
                selectedCandidates.map { candidate ->
                    VoteSelection(
                        candidateId = checkNotNull(candidate.id) { "후보 식별자가 없습니다." },
                        memberId = myMemberId
                    )
                }
            )
            // 위 일괄 삭제가 영속성 컨텍스트를 비우므로 제출 기록은 삭제 뒤에 조회
            val submission = voteSubmissionRepository.findByScheduleIdAndMemberId(scheduleId, myMemberId)
            if (submission == null) {
                voteSubmissionRepository.saveAndFlush(
                    VoteSubmission(scheduleId = scheduleId, memberId = myMemberId, submittedAt = submittedAt)
                )
            } else {
                submission.resubmit(submittedAt)
            }
        } catch (ex: DataIntegrityViolationException) {
            // 같은 일정의 제출은 일정 잠금으로 순서대로 처리되며, unique 제약 위반은 안전장치로 409 변환
            // 그 외 무결성 오류는 그대로 전달
            if (!ex.violates(VoteSelection.UK_CANDIDATE_ID_MEMBER_ID) && !ex.violates(VoteSubmission.UK_SCHEDULE_ID_MEMBER_ID)) {
                throw ex
            }
            throw ApiException(ErrorCode.CONFLICT, "투표 제출 중 충돌이 발생했습니다. 다시 시도해 주세요.")
        }

        return MyVoteSubmitResponse(
            scheduleId = scheduleId,
            meetingTimes = selectedCandidates.map { it.meetingTime.withOffsetSameInstant(KST) },
            submittedAt = submittedAt.withOffsetSameInstant(KST)
        )
    }

    @Transactional(readOnly = true)
    fun getVoteParticipation(meetingId: Long, userId: Long, scheduleId: Long): VoteParticipationResponse {
        memberService.validateAdmin(meetingId, userId)
        findSchedule(meetingId, scheduleId)
        findCandidates(scheduleId)

        // 응답한 구성원별 마지막 제출 시각
        val submittedAtByMemberId = voteSubmissionRepository.findAllByScheduleId(scheduleId)
            .associate { it.memberId to it.submittedAt }

        // 조회 시점의 구성원 전체 대상 (투표 생성 후 가입자 포함, 1-7과 같은 memberId 오름차순)
        val meetingMembers = memberRepository.findAllByMeetingIdOrderByIdAsc(meetingId)
        // 구성원마다 사용자를 조회하지 않도록 한 번에 조회
        val usersById = appUserRepository.findAllById(meetingMembers.map { it.userId }).associateBy { it.id }
        val members = meetingMembers.map { member ->
            val memberId = checkNotNull(member.id) { "구성원 식별자가 없습니다." }
            val submittedAt = submittedAtByMemberId[memberId]
            val user = usersById[member.userId]
            VoteMemberResponse(
                memberId = memberId,
                userName = user?.name ?: WITHDRAWN_USER_NAME,
                profileColor = user?.profileColor ?: ProfileColor.LIGHT_BLUE,
                responded = submittedAt != null,
                submittedAt = submittedAt?.withOffsetSameInstant(KST)
            )
        }

        return VoteParticipationResponse(
            memberCount = members.size.toLong(),
            respondedCount = members.count { it.responded }.toLong(),
            members = members
        )
    }

    @Transactional
    fun confirmVote(
        meetingId: Long,
        userId: Long,
        scheduleId: Long,
        request: VoteConfirmRequest
    ): VoteConfirmResponse {
        memberService.validateAdmin(meetingId, userId)
        val schedule = findScheduleForUpdate(meetingId, scheduleId)
        val candidates = findCandidates(scheduleId)

        // 마감 전에도 확정 가능, 이미 확정·취소된 일정은 변경 불가
        if (schedule.status != ScheduleStatus.VOTING) {
            throw ApiException(ErrorCode.UNPROCESSABLE_ENTITY, "진행 중인 투표만 확정할 수 있습니다.")
        }

        val meetingTime = requireNotNull(request.meetingTime) { "확정할 후보 시간은 필수입니다." }
        if (candidates.none { it.meetingTime.toInstant() == meetingTime.toInstant() }) {
            throw ApiException(ErrorCode.VALIDATION_ERROR, "후보에 없는 시간입니다.")
        }

        // 변경 감지로 확정 시간과 상태 반영 (후보·선택·제출 기록은 확정 후 조회를 위해 유지)
        schedule.startsAt = meetingTime
        schedule.status = ScheduleStatus.CONFIRMED

        return VoteConfirmResponse(
            scheduleId = scheduleId,
            title = schedule.title,
            startAt = schedule.startsAt.withOffsetSameInstant(KST),
            status = schedule.status
        )
    }

    // 다른 모임의 일정도 존재하지 않는 투표로 처리
    private fun findSchedule(meetingId: Long, scheduleId: Long): Schedule =
        scheduleRepository.findByIdAndMeetingId(scheduleId, meetingId)
            ?: throw ApiException(ErrorCode.NOT_FOUND, VOTE_NOT_FOUND_MESSAGE)

    // 제출·확정은 일정 행을 잠근 뒤 읽어, 같은 일정의 앞선 요청이 끝난 뒤의 상태로 검사
    private fun findScheduleForUpdate(meetingId: Long, scheduleId: Long): Schedule =
        scheduleRepository.findByIdAndMeetingIdForUpdate(scheduleId, meetingId)
            ?: throw ApiException(ErrorCode.NOT_FOUND, VOTE_NOT_FOUND_MESSAGE)

    // 후보가 없는 일정(직접 등록한 일정)은 투표가 없는 것으로 판단, 후보는 시간 오름차순
    private fun findCandidates(scheduleId: Long): List<VoteCandidate> =
        voteCandidateRepository.findAllByScheduleId(scheduleId)
            .ifEmpty { throw ApiException(ErrorCode.NOT_FOUND, VOTE_NOT_FOUND_MESSAGE) }
            .sortedBy { it.meetingTime.toInstant() }

    // 투표로 만든 일정은 생성 시 마감 일시를 저장하므로 후보가 있으면 항상 존재
    private fun voteDeadlineOf(schedule: Schedule): OffsetDateTime =
        checkNotNull(schedule.voteDeadlineAt) { "투표 마감 일시가 없습니다." }

    // VOTING 상태이고 마감 전이면 투표 진행 중
    private fun isVotingOpen(schedule: Schedule, voteDeadlineAt: OffsetDateTime): Boolean =
        schedule.status == ScheduleStatus.VOTING && OffsetDateTime.now().isBefore(voteDeadlineAt)

    // 표기(+09:00, Z)가 달라도 같은 순간이면 같은 시간으로 판단
    private fun validateNoDuplicate(meetingTimes: List<OffsetDateTime>) {
        if (meetingTimes.map { it.toInstant() }.toSet().size != meetingTimes.size) {
            throw ApiException(ErrorCode.VALIDATION_ERROR, "후보 시간은 중복될 수 없습니다.")
        }
    }

    // 위반한 제약 이름 확인 (PostgreSQL은 제약 이름 그대로, H2는 "public.<이름> INDEX ..." 형태라 포함 여부로 비교)
    private fun DataIntegrityViolationException.violates(constraintName: String): Boolean {
        val violation = cause as? ConstraintViolationException ?: return false
        return violation.constraintName?.contains(constraintName, ignoreCase = true) == true
    }

    companion object {
        private const val VOTE_NOT_FOUND_MESSAGE = "투표를 찾을 수 없습니다."
        private const val WITHDRAWN_USER_NAME = "탈퇴한 사용자"

        // 응답 일시는 KST(+09:00) 기준
        private val KST: ZoneOffset = ZoneOffset.ofHours(9)
    }
}
