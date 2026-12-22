package com.teamani.moamoa.schedule

import com.teamani.moamoa.attendance.entity.Attendance
import com.teamani.moamoa.attendance.entity.AttendanceStatus
import com.teamani.moamoa.attendance.repository.AttendanceRepository
import com.teamani.moamoa.global.exception.ApiException
import com.teamani.moamoa.global.exception.ErrorCode
import com.teamani.moamoa.meeting.entity.Meeting
import com.teamani.moamoa.meeting.repository.MeetingRepository
import com.teamani.moamoa.member.entity.Member
import com.teamani.moamoa.member.entity.MemberRole
import com.teamani.moamoa.member.repository.MemberRepository
import com.teamani.moamoa.schedule.entity.Schedule
import com.teamani.moamoa.schedule.repository.ScheduleRepository
import com.teamani.moamoa.schedule.service.ScheduleService
import com.teamani.moamoa.settlement.entity.PaymentStatus
import com.teamani.moamoa.settlement.entity.Settlement
import com.teamani.moamoa.settlement.entity.SettlementMember
import com.teamani.moamoa.settlement.entity.SettlementStatus
import com.teamani.moamoa.settlement.repository.SettlementMemberRepository
import com.teamani.moamoa.settlement.repository.SettlementRepository
import com.teamani.moamoa.vote.entity.VoteCandidate
import com.teamani.moamoa.vote.entity.VoteSelection
import com.teamani.moamoa.vote.entity.VoteSubmission
import com.teamani.moamoa.vote.repository.VoteCandidateRepository
import com.teamani.moamoa.vote.repository.VoteSelectionRepository
import com.teamani.moamoa.vote.repository.VoteSubmissionRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.reset
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import java.time.OffsetDateTime
import java.util.UUID

// 실제 트랜잭션·DB에서 일정 삭제 시 출석·투표 정리, 정산 연결 해제, 실패 시 롤백을 검증
@SpringBootTest
@ActiveProfiles("test")
class ScheduleDeleteIntegrationTests : BehaviorSpec() {

    override fun extensions() = listOf(SpringExtension)

    @Autowired
    lateinit var scheduleService: ScheduleService

    @MockitoSpyBean
    lateinit var scheduleRepository: ScheduleRepository

    @Autowired
    lateinit var attendanceRepository: AttendanceRepository

    @Autowired
    lateinit var voteCandidateRepository: VoteCandidateRepository

    @Autowired
    lateinit var voteSelectionRepository: VoteSelectionRepository

    @Autowired
    lateinit var voteSubmissionRepository: VoteSubmissionRepository

    @Autowired
    lateinit var settlementMemberRepository: SettlementMemberRepository

    @Autowired
    lateinit var settlementRepository: SettlementRepository

    @Autowired
    lateinit var meetingRepository: MeetingRepository

    @Autowired
    lateinit var memberRepository: MemberRepository

    init {
        Given("출석·투표 기록과 연결된 정산이 있는 일정이 있을 때") {
            val meetingId = savedMeeting()
            val scheduleId = savedSchedule(meetingId)
            val otherScheduleId = savedSchedule(meetingId)
            val candidateId = saveRecords(scheduleId)
            val otherCandidateId = saveRecords(otherScheduleId)
            val settlement = savedSettlement(meetingId, scheduleId)
            val settlementId = checkNotNull(settlement.id)
            val paymentId = savedPayment(settlementId)

            When("일정을 삭제하면") {
                scheduleService.deleteSchedule(meetingId, ADMIN_USER_ID, scheduleId)

                Then("일정과 해당 일정의 출석·투표 기록이 삭제된다") {
                    scheduleRepository.findById(scheduleId).isPresent shouldBe false
                    attendanceRepository.findAllByScheduleId(scheduleId) shouldBe emptyList()
                    voteRecordCounts(scheduleId, candidateId) shouldBe listOf(0, 0, 0)
                }

                Then("정산은 ID·금액·상태와 납부 내역이 그대로 남고 연결된 일정만 해제된다") {
                    val remained = settlementRepository.findById(settlementId).orElseThrow()
                    remained.scheduleId.shouldBeNull()
                    remained.title shouldBe settlement.title
                    remained.totalAmount shouldBe settlement.totalAmount
                    remained.status shouldBe SettlementStatus.IN_PROGRESS

                    val payment = settlementMemberRepository.findById(paymentId).orElseThrow()
                    payment.amount shouldBe 10000
                    payment.status shouldBe PaymentStatus.PAID
                    payment.submittedAt?.toInstant() shouldBe SUBMITTED_AT.toInstant()
                    payment.confirmedAt?.toInstant() shouldBe CONFIRMED_AT.toInstant()
                }

                Then("다른 일정의 출석·투표 기록은 남는다") {
                    attendanceRepository.findAllByScheduleId(otherScheduleId).size shouldBe 1
                    voteRecordCounts(otherScheduleId, otherCandidateId) shouldBe listOf(1, 1, 1)
                }
            }
        }

        Given("연결 기록을 모두 정리한 뒤 마지막 일정 삭제에서 오류가 나는 상황에서") {
            val meetingId = savedMeeting()
            val scheduleId = savedSchedule(meetingId)
            val candidateId = saveRecords(scheduleId)
            val settlementId = checkNotNull(savedSettlement(meetingId, scheduleId).id)

            When("일정을 삭제하면") {
                doThrow(IllegalStateException("일정 삭제 실패")).`when`(scheduleRepository).delete(any(Schedule::class.java))
                val exception = shouldThrow<IllegalStateException> {
                    scheduleService.deleteSchedule(meetingId, ADMIN_USER_ID, scheduleId)
                }
                reset(scheduleRepository)

                Then("먼저 실행한 출석·투표 삭제와 정산 연결 해제까지 모두 롤백되어 그대로 남는다") {
                    exception.message shouldBe "일정 삭제 실패"
                    scheduleRepository.findById(scheduleId).isPresent shouldBe true
                    attendanceRepository.findAllByScheduleId(scheduleId).size shouldBe 1
                    voteRecordCounts(scheduleId, candidateId) shouldBe listOf(1, 1, 1)
                    settlementRepository.findById(settlementId).orElseThrow().scheduleId shouldBe scheduleId
                }
            }
        }

        Given("출석·투표 기록이 있는 일정을 관리자가 아닌 사용자나 종료된 모임에서 삭제하려 할 때") {
            val meetingId = savedMeeting()
            val scheduleId = savedSchedule(meetingId)
            val candidateId = saveRecords(scheduleId)
            val endedMeetingId = savedMeeting(ended = true)
            val endedMeetingScheduleId = savedSchedule(endedMeetingId)

            When("일반 구성원이 삭제하면") {
                val exception = shouldThrow<ApiException> {
                    scheduleService.deleteSchedule(meetingId, MEMBER_USER_ID, scheduleId)
                }

                Then("403 FORBIDDEN이고 일정과 출석·투표 기록이 그대로 남는다") {
                    exception.errorCode shouldBe ErrorCode.FORBIDDEN
                    scheduleRepository.findById(scheduleId).isPresent shouldBe true
                    attendanceRepository.findAllByScheduleId(scheduleId).size shouldBe 1
                    voteRecordCounts(scheduleId, candidateId) shouldBe listOf(1, 1, 1)
                }
            }

            When("종료된 모임의 관리자가 삭제하면") {
                val exception = shouldThrow<ApiException> {
                    scheduleService.deleteSchedule(endedMeetingId, ADMIN_USER_ID, endedMeetingScheduleId)
                }

                Then("404 NOT_FOUND이고 일정이 그대로 남는다") {
                    exception.errorCode shouldBe ErrorCode.NOT_FOUND
                    scheduleRepository.findById(endedMeetingScheduleId).isPresent shouldBe true
                }
            }
        }
    }

    // 관리자(ADMIN_USER_ID)와 일반 구성원(MEMBER_USER_ID)이 있는 모임 저장
    private fun savedMeeting(ended: Boolean = false): Long {
        val meeting = Meeting(name = "모아모아", inviteCode = UUID.randomUUID().toString().take(8))
        if (ended) {
            meeting.end()
        }
        val meetingId = checkNotNull(meetingRepository.save(meeting).id)
        memberRepository.save(Member(meetingId = meetingId, userId = ADMIN_USER_ID, role = MemberRole.ADMIN))
        memberRepository.save(Member(meetingId = meetingId, userId = MEMBER_USER_ID, role = MemberRole.MEMBER))
        return meetingId
    }

    private fun savedSchedule(meetingId: Long): Long =
        checkNotNull(
            scheduleRepository.save(
                Schedule(
                    meetingId = meetingId,
                    title = "정기 모임",
                    startsAt = OffsetDateTime.parse("2099-10-11T19:00:00+09:00")
                )
            ).id
        )

    // 출석 기록과 투표 후보·선택·제출 기록을 하나씩 저장하고 후보 ID 반환
    private fun saveRecords(scheduleId: Long): Long {
        attendanceRepository.save(Attendance(memberId = 3L, scheduleId = scheduleId, status = AttendanceStatus.PRESENT))
        val candidateId = checkNotNull(
            voteCandidateRepository.save(
                VoteCandidate(scheduleId = scheduleId, meetingTime = OffsetDateTime.parse("2099-10-11T19:00:00+09:00"))
            ).id
        )
        voteSelectionRepository.save(VoteSelection(candidateId = candidateId, memberId = 3L))
        voteSubmissionRepository.save(VoteSubmission(scheduleId = scheduleId, memberId = 3L, submittedAt = SUBMITTED_AT))
        return candidateId
    }

    // 일정의 후보·선택·제출 기록 수 (선택은 후보가 지워져도 남은 행을 찾도록 후보 ID로 조회)
    private fun voteRecordCounts(scheduleId: Long, candidateId: Long): List<Int> = listOf(
        voteCandidateRepository.findAllByScheduleId(scheduleId).size,
        voteSelectionRepository.findAll().count { it.candidateId == candidateId },
        voteSubmissionRepository.findAllByScheduleId(scheduleId).size
    )

    private fun savedSettlement(meetingId: Long, scheduleId: Long): Settlement =
        settlementRepository.save(
            Settlement(
                meetingId = meetingId,
                scheduleId = scheduleId,
                title = "정기 모임 식비",
                totalAmount = 10000,
                bankName = "국민은행",
                accountNumber = "123456789012",
                accountHolder = "김모아",
                dueAt = OffsetDateTime.parse("2099-10-20T23:59:00+09:00")
            )
        )

    private fun savedPayment(settlementId: Long): Long =
        checkNotNull(
            settlementMemberRepository.save(
                SettlementMember(
                    settlementId = settlementId,
                    memberId = 3L,
                    amount = 10000,
                    status = PaymentStatus.PAID,
                    submittedAt = SUBMITTED_AT,
                    confirmedAt = CONFIRMED_AT
                )
            ).id
        )

    companion object {
        private val SUBMITTED_AT: OffsetDateTime = OffsetDateTime.parse("2099-10-12T10:00:00+09:00")
        private val CONFIRMED_AT: OffsetDateTime = OffsetDateTime.parse("2099-10-13T10:00:00+09:00")
        private const val ADMIN_USER_ID = 9601L
        private const val MEMBER_USER_ID = 9602L
    }
}
