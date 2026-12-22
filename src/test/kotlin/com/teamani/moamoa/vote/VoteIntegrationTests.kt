package com.teamani.moamoa.vote

import com.jayway.jsonpath.JsonPath
import com.teamani.moamoa.global.auth.JwtTokenProvider
import com.teamani.moamoa.meeting.entity.Meeting
import com.teamani.moamoa.meeting.repository.MeetingRepository
import com.teamani.moamoa.member.entity.Member
import com.teamani.moamoa.member.entity.MemberRole
import com.teamani.moamoa.member.repository.MemberRepository
import com.teamani.moamoa.member.service.MemberService
import com.teamani.moamoa.schedule.entity.Schedule
import com.teamani.moamoa.schedule.entity.ScheduleStatus
import com.teamani.moamoa.schedule.repository.ScheduleRepository
import com.teamani.moamoa.vote.dto.MyVoteSubmitRequest
import com.teamani.moamoa.vote.entity.VoteCandidate
import com.teamani.moamoa.vote.entity.VoteSelection
import com.teamani.moamoa.vote.entity.VoteSubmission
import com.teamani.moamoa.vote.repository.VoteCandidateRepository
import com.teamani.moamoa.vote.repository.VoteSelectionRepository
import com.teamani.moamoa.vote.repository.VoteSubmissionRepository
import com.teamani.moamoa.vote.service.VoteService
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.transaction.support.TransactionTemplate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

// 실제 트랜잭션·DB를 거친 투표 흐름과 모임 탈퇴 연동 검증 (Controller·Service 테스트는 mock 사용)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class VoteIntegrationTests : BehaviorSpec() {

    override fun extensions() = listOf(SpringExtension)

    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var jwtTokenProvider: JwtTokenProvider

    @Autowired
    lateinit var meetingRepository: MeetingRepository

    @Autowired
    lateinit var memberRepository: MemberRepository

    @Autowired
    lateinit var scheduleRepository: ScheduleRepository

    @Autowired
    lateinit var voteCandidateRepository: VoteCandidateRepository

    @Autowired
    lateinit var voteSelectionRepository: VoteSelectionRepository

    @Autowired
    lateinit var voteSubmissionRepository: VoteSubmissionRepository

    @Autowired
    lateinit var memberService: MemberService

    @Autowired
    lateinit var voteService: VoteService

    @Autowired
    lateinit var transactionTemplate: TransactionTemplate

    private val firstTime = OffsetDateTime.parse("2026-11-01T19:00:00+09:00")
    private val secondTime = OffsetDateTime.parse("2026-11-02T19:00:00+09:00")
    private val secondTimeUtc = OffsetDateTime.parse("2026-11-02T10:00:00Z")

    // 같은 일정에서 구성원이 고른 후보 시간을 오름차순으로 조회
    private fun selectedTimesOf(scheduleId: Long, memberId: Long): List<OffsetDateTime> {
        val timeByCandidateId = voteCandidateRepository.findAllByScheduleId(scheduleId).associate { it.id to it.meetingTime }
        return voteSelectionRepository.findAllByScheduleId(scheduleId)
            .filter { it.memberId == memberId }
            .mapNotNull { timeByCandidateId[it.candidateId] }
            .sortedBy { it.toInstant() }
    }

    // 같은 일정에서 구성원이 고른 선택 행 조회
    private fun selectionsOf(scheduleId: Long, memberId: Long): List<VoteSelection> =
        voteSelectionRepository.findAllByScheduleId(scheduleId).filter { it.memberId == memberId }

    // 투표 중인 일정과 후보 저장 후 일정 ID 반환 (5-1과 같은 형태)
    private fun savedVotingSchedule(meetingId: Long, deadline: OffsetDateTime = OffsetDateTime.now().plusDays(1)): Long {
        val scheduleId = checkNotNull(
            scheduleRepository.save(
                Schedule(
                    meetingId = meetingId,
                    title = "11월 정기 모임",
                    startsAt = firstTime,
                    voteDeadlineAt = deadline,
                    status = ScheduleStatus.VOTING
                )
            ).id
        )
        voteCandidateRepository.saveAll(listOf(firstTime, secondTime).map { VoteCandidate(scheduleId = scheduleId, meetingTime = it) })
        return scheduleId
    }

    init {
        afterTest {
            voteSelectionRepository.deleteAll()
            voteSubmissionRepository.deleteAll()
            voteCandidateRepository.deleteAll()
            scheduleRepository.deleteAll()
            memberRepository.deleteAll()
            meetingRepository.deleteAll()
        }

        Given("ADMIN이 투표를 만들고 제출·확정할 때") {
            When("생성 → 제출 → 재제출 → 확정 순서로 요청하면") {
                Then("응답이 중복 저장되지 않고, 확정 후 일정 시간과 상태가 바뀌며 이후 제출은 422로 거절된다") {
                    val meetingId = checkNotNull(meetingRepository.save(Meeting(name = "모아모아", inviteCode = "VOTE0001")).id)
                    val adminMemberId = checkNotNull(
                        memberRepository.save(Member(meetingId = meetingId, userId = USER_ID, role = MemberRole.ADMIN)).id
                    )
                    memberRepository.save(Member(meetingId = meetingId, userId = 2L, role = MemberRole.MEMBER))
                    val deadline = OffsetDateTime.now(ZoneOffset.UTC).plusDays(1).truncatedTo(ChronoUnit.SECONDS)
                    val firstTimeUtc = firstTime.withOffsetSameInstant(ZoneOffset.UTC)

                    // 5-1 투표 생성 (후보를 다른 표기와 역순으로 전달)
                    val createResult = mockMvc.post("/v1/meetings/$meetingId/schedule-votes") {
                        header(HttpHeaders.AUTHORIZATION, bearer())
                        contentType = MediaType.APPLICATION_JSON
                        content = """{"title":"11월 정기 모임","voteDeadlineAt":"$deadline",""" +
                            """"meetingTimes":["$secondTime","$firstTimeUtc"]}"""
                    }.andExpect {
                        status { isCreated() }
                        jsonPath("$.data.meetingTimes[0]") { value("2026-11-01T19:00:00+09:00") }
                    }.andReturn()
                    val scheduleId = JsonPath.read<Int>(createResult.response.contentAsString, "$.data.scheduleId").toLong()

                    val votingSchedule = scheduleRepository.findById(scheduleId).orElseThrow()
                    votingSchedule.status shouldBe ScheduleStatus.VOTING
                    votingSchedule.startsAt.toInstant() shouldBe firstTime.toInstant()
                    votingSchedule.voteDeadlineAt?.toInstant() shouldBe deadline.toInstant()
                    voteCandidateRepository.findAllByScheduleId(scheduleId).map { it.meetingTime.toInstant() }.sorted() shouldContainExactly
                        listOf(firstTime.toInstant(), secondTime.toInstant())
                    // 투표를 만든 관리자도 제출 전까지는 선택·제출 기록 없음
                    voteSubmissionRepository.findAllByScheduleId(scheduleId).shouldBeEmpty()

                    // 5-3 첫 제출 후 다른 표기로 재제출
                    mockMvc.put("/v1/meetings/$meetingId/schedules/$scheduleId/votes/me") {
                        header(HttpHeaders.AUTHORIZATION, bearer())
                        contentType = MediaType.APPLICATION_JSON
                        content = """{"meetingTimes":["$firstTime"]}"""
                    }.andExpect { status { isOk() } }
                    mockMvc.put("/v1/meetings/$meetingId/schedules/$scheduleId/votes/me") {
                        header(HttpHeaders.AUTHORIZATION, bearer())
                        contentType = MediaType.APPLICATION_JSON
                        content = """{"meetingTimes":["$secondTimeUtc"]}"""
                    }.andExpect {
                        status { isOk() }
                        jsonPath("$.data.meetingTimes[0]") { value("2026-11-02T19:00:00+09:00") }
                    }

                    voteSelectionRepository.findAllByScheduleId(scheduleId) shouldHaveSize 1
                    selectedTimesOf(scheduleId, adminMemberId).map { it.toInstant() } shouldContainExactly listOf(secondTime.toInstant())
                    voteSubmissionRepository.findAllByScheduleId(scheduleId).map { it.memberId } shouldContainExactly listOf(adminMemberId)

                    // 5-2 투표 현황
                    mockMvc.get("/v1/meetings/$meetingId/schedules/$scheduleId/candidates") {
                        header(HttpHeaders.AUTHORIZATION, bearer())
                    }.andExpect {
                        status { isOk() }
                        jsonPath("$.data.votingOpen") { value(true) }
                        jsonPath("$.data.memberCount") { value(2) }
                        jsonPath("$.data.respondedCount") { value(1) }
                        jsonPath("$.data.candidates[1].meetingTime") { value("2026-11-02T19:00:00+09:00") }
                        jsonPath("$.data.candidates[1].availableCount") { value(1) }
                        jsonPath("$.data.candidates[1].selectedByMe") { value(true) }
                    }

                    // 5-5 마감 전 확정
                    mockMvc.post("/v1/meetings/$meetingId/schedules/$scheduleId/confirmation") {
                        header(HttpHeaders.AUTHORIZATION, bearer())
                        contentType = MediaType.APPLICATION_JSON
                        content = """{"meetingTime":"$secondTimeUtc"}"""
                    }.andExpect {
                        status { isOk() }
                        jsonPath("$.data.startAt") { value("2026-11-02T19:00:00+09:00") }
                        jsonPath("$.data.status") { value("CONFIRMED") }
                    }

                    val confirmedSchedule = scheduleRepository.findById(scheduleId).orElseThrow()
                    confirmedSchedule.status shouldBe ScheduleStatus.CONFIRMED
                    confirmedSchedule.startsAt.toInstant() shouldBe secondTime.toInstant()

                    // 확정 후에도 현황 조회 가능, 제출은 거절되고 기존 선택 유지
                    mockMvc.get("/v1/meetings/$meetingId/schedules/$scheduleId/candidates") {
                        header(HttpHeaders.AUTHORIZATION, bearer())
                    }.andExpect {
                        status { isOk() }
                        jsonPath("$.data.status") { value("CONFIRMED") }
                        jsonPath("$.data.votingOpen") { value(false) }
                    }
                    mockMvc.put("/v1/meetings/$meetingId/schedules/$scheduleId/votes/me") {
                        header(HttpHeaders.AUTHORIZATION, bearer())
                        contentType = MediaType.APPLICATION_JSON
                        content = """{"meetingTimes":["$firstTime"]}"""
                    }.andExpect {
                        status { isEqualTo(422) }
                        jsonPath("$.error.code") { value("UNPROCESSABLE_ENTITY") }
                    }
                    selectedTimesOf(scheduleId, adminMemberId).map { it.toInstant() } shouldContainExactly listOf(secondTime.toInstant())
                }
            }
        }

        Given("직접 등록한 일정(투표 후보 없음)이 있을 때") {
            When("투표 현황을 조회하면") {
                Then("404 NOT_FOUND를 응답한다") {
                    val meetingId = checkNotNull(meetingRepository.save(Meeting(name = "모아모아", inviteCode = "VOTE0002")).id)
                    memberRepository.save(Member(meetingId = meetingId, userId = USER_ID, role = MemberRole.MEMBER))
                    val scheduleId = checkNotNull(
                        scheduleRepository.save(Schedule(meetingId = meetingId, title = "직접 등록 일정", startsAt = firstTime)).id
                    )

                    mockMvc.get("/v1/meetings/$meetingId/schedules/$scheduleId/candidates") {
                        header(HttpHeaders.AUTHORIZATION, bearer())
                    }.andExpect {
                        status { isNotFound() }
                        jsonPath("$.error.code") { value("NOT_FOUND") }
                    }
                }
            }
        }

        Given("한 트랜잭션 안에서 같은 구성원이 투표를 다시 제출할 때") {
            When("이전 제출로 저장한 선택을 id로 다시 조회하면") {
                Then("벌크 삭제 후 영속성 컨텍스트가 비워져 삭제된 선택이 조회되지 않고, 제출 기록은 하나로 유지되며 제출 일시만 바뀐다") {
                    val meetingId = checkNotNull(meetingRepository.save(Meeting(name = "모아모아", inviteCode = "VOTE0004")).id)
                    memberRepository.save(Member(meetingId = meetingId, userId = 99L, role = MemberRole.ADMIN))
                    val memberId = checkNotNull(
                        memberRepository.save(Member(meetingId = meetingId, userId = USER_ID, role = MemberRole.MEMBER)).id
                    )
                    val scheduleId = savedVotingSchedule(meetingId)

                    transactionTemplate.executeWithoutResult {
                        voteService.submitMyVote(meetingId, USER_ID, scheduleId, MyVoteSubmitRequest(listOf(firstTime)))
                        val previousIds = selectionsOf(scheduleId, memberId).map { checkNotNull(it.id) }
                        val submissionId = voteSubmissionRepository.findByScheduleIdAndMemberId(scheduleId, memberId)?.id

                        val second = voteService.submitMyVote(meetingId, USER_ID, scheduleId, MyVoteSubmitRequest(listOf(secondTime)))

                        previousIds.map { voteSelectionRepository.findById(it).isPresent }.distinct() shouldContainExactly listOf(false)
                        selectedTimesOf(scheduleId, memberId).map { it.toInstant() } shouldContainExactly listOf(secondTime.toInstant())
                        val submissions = voteSubmissionRepository.findAllByScheduleId(scheduleId)
                        submissions.map { it.id } shouldContainExactly listOf(submissionId)
                        submissions.single().submittedAt.toInstant() shouldBe second.submittedAt.toInstant()
                    }
                }
            }
        }

        Given("서로 다른 사용자가 같은 투표에 응답할 때") {
            When("각자의 액세스 토큰으로 제출하면") {
                Then("토큰의 사용자가 속한 구성원으로 저장되고 다른 구성원의 행은 바뀌지 않는다") {
                    val meetingId = checkNotNull(meetingRepository.save(Meeting(name = "모아모아", inviteCode = "VOTE0005")).id)
                    val adminMemberId = checkNotNull(
                        memberRepository.save(Member(meetingId = meetingId, userId = USER_ID, role = MemberRole.ADMIN)).id
                    )
                    val otherMemberId = checkNotNull(
                        memberRepository.save(Member(meetingId = meetingId, userId = OTHER_USER_ID, role = MemberRole.MEMBER)).id
                    )
                    val scheduleId = savedVotingSchedule(meetingId)

                    mockMvc.put("/v1/meetings/$meetingId/schedules/$scheduleId/votes/me") {
                        header(HttpHeaders.AUTHORIZATION, bearer(OTHER_USER_ID))
                        contentType = MediaType.APPLICATION_JSON
                        content = """{"meetingTimes":["$firstTime"]}"""
                    }.andExpect { status { isOk() } }

                    selectedTimesOf(scheduleId, otherMemberId).map { it.toInstant() } shouldContainExactly listOf(firstTime.toInstant())
                    voteSubmissionRepository.findAllByScheduleId(scheduleId).map { it.memberId } shouldContainExactly listOf(otherMemberId)
                    selectionsOf(scheduleId, adminMemberId).shouldBeEmpty()

                    // 투표 현황의 내 선택은 요청한 사용자 기준
                    mockMvc.get("/v1/meetings/$meetingId/schedules/$scheduleId/candidates") {
                        header(HttpHeaders.AUTHORIZATION, bearer(OTHER_USER_ID))
                    }.andExpect {
                        status { isOk() }
                        jsonPath("$.data.candidates[0].selectedByMe") { value(true) }
                    }
                    mockMvc.get("/v1/meetings/$meetingId/schedules/$scheduleId/candidates") {
                        header(HttpHeaders.AUTHORIZATION, bearer())
                    }.andExpect {
                        status { isOk() }
                        jsonPath("$.data.candidates[0].selectedByMe") { value(false) }
                    }
                }
            }
        }

        Given("액세스 토큰 없이 투표 API를 요청할 때") {
            When("투표 생성과 내 투표 제출을 요청하면") {
                Then("401 UNAUTHORIZED를 응답하고 일정과 투표 응답이 저장되지 않는다") {
                    val meetingId = checkNotNull(meetingRepository.save(Meeting(name = "모아모아", inviteCode = "VOTE0006")).id)
                    val adminMemberId = checkNotNull(
                        memberRepository.save(Member(meetingId = meetingId, userId = USER_ID, role = MemberRole.ADMIN)).id
                    )
                    val deadline = OffsetDateTime.now(ZoneOffset.UTC).plusDays(1).truncatedTo(ChronoUnit.SECONDS)
                    val scheduleId = savedVotingSchedule(meetingId, deadline)

                    mockMvc.post("/v1/meetings/$meetingId/schedule-votes") {
                        contentType = MediaType.APPLICATION_JSON
                        content = """{"title":"12월 정기 모임","voteDeadlineAt":"$deadline","meetingTimes":["$secondTime"]}"""
                    }.andExpect {
                        status { isUnauthorized() }
                        jsonPath("$.error.code") { value("UNAUTHORIZED") }
                    }
                    mockMvc.put("/v1/meetings/$meetingId/schedules/$scheduleId/votes/me") {
                        contentType = MediaType.APPLICATION_JSON
                        content = """{"meetingTimes":["$firstTime"]}"""
                    }.andExpect {
                        status { isUnauthorized() }
                        jsonPath("$.error.code") { value("UNAUTHORIZED") }
                    }

                    scheduleRepository.findAll().filter { it.meetingId == meetingId }.map { it.id } shouldContainExactly
                        listOf(scheduleId)
                    selectionsOf(scheduleId, adminMemberId).shouldBeEmpty()
                    voteSubmissionRepository.findAllByScheduleId(scheduleId).shouldBeEmpty()
                }
            }
        }

        Given("투표에 응답한 MEMBER가 있을 때") {
            When("그 구성원이 모임을 탈퇴하면") {
                Then("그 구성원의 선택·제출 기록이 함께 삭제되고 후보와 다른 구성원의 기록은 유지된다") {
                    val meetingId = checkNotNull(meetingRepository.save(Meeting(name = "모아모아", inviteCode = "VOTE0003")).id)
                    val adminMemberId = checkNotNull(
                        memberRepository.save(Member(meetingId = meetingId, userId = 99L, role = MemberRole.ADMIN)).id
                    )
                    val leavingMemberId = checkNotNull(
                        memberRepository.save(Member(meetingId = meetingId, userId = USER_ID, role = MemberRole.MEMBER)).id
                    )
                    val scheduleId = savedVotingSchedule(meetingId)
                    val candidateIds = voteCandidateRepository.findAllByScheduleId(scheduleId).mapNotNull { it.id }
                    voteSelectionRepository.saveAll(
                        listOf(
                            VoteSelection(candidateId = candidateIds.first(), memberId = adminMemberId),
                            VoteSelection(candidateId = candidateIds.first(), memberId = leavingMemberId),
                            VoteSelection(candidateId = candidateIds.last(), memberId = leavingMemberId),
                        )
                    )
                    voteSubmissionRepository.saveAll(
                        listOf(adminMemberId, leavingMemberId).map {
                            VoteSubmission(scheduleId = scheduleId, memberId = it, submittedAt = OffsetDateTime.now())
                        }
                    )

                    mockMvc.delete("/v1/meetings/$meetingId/members/me") {
                        header(HttpHeaders.AUTHORIZATION, "Bearer ${jwtTokenProvider.createAccessToken(USER_ID)}")
                    }.andExpect {
                        status { isOk() }
                    }

                    voteSelectionRepository.findAllByScheduleId(scheduleId).map { it.memberId } shouldContainExactly listOf(adminMemberId)
                    voteSubmissionRepository.findAllByScheduleId(scheduleId).map { it.memberId } shouldContainExactly listOf(adminMemberId)
                    voteCandidateRepository.findAllByScheduleId(scheduleId) shouldHaveSize 2
                    memberRepository.countByMeetingId(meetingId) shouldBe 1L
                }
            }
        }

        Given("투표를 만든 관리자 외에 다른 관리자가 있을 때") {
            When("아무도 응답하지 않은 투표를 만든 관리자가 회원 탈퇴로 모든 모임에서 나가면") {
                Then("후보와 마감이 남아 다른 구성원이 현황을 조회하고 제출할 수 있다") {
                    val meetingId = checkNotNull(meetingRepository.save(Meeting(name = "모아모아", inviteCode = "VOTE0007")).id)
                    memberRepository.save(Member(meetingId = meetingId, userId = USER_ID, role = MemberRole.ADMIN))
                    memberRepository.save(Member(meetingId = meetingId, userId = OTHER_USER_ID, role = MemberRole.ADMIN))
                    val scheduleId = createdVoteScheduleId(meetingId)

                    transactionTemplate.executeWithoutResult { memberService.leaveAllMeetings(USER_ID) }

                    mockMvc.get("/v1/meetings/$meetingId/schedules/$scheduleId/candidates") {
                        header(HttpHeaders.AUTHORIZATION, bearer(OTHER_USER_ID))
                    }.andExpect {
                        status { isOk() }
                        jsonPath("$.data.votingOpen") { value(true) }
                        jsonPath("$.data.candidates.length()") { value(2) }
                        jsonPath("$.data.respondedCount") { value(0) }
                    }
                    mockMvc.put("/v1/meetings/$meetingId/schedules/$scheduleId/votes/me") {
                        header(HttpHeaders.AUTHORIZATION, bearer(OTHER_USER_ID))
                        contentType = MediaType.APPLICATION_JSON
                        content = """{"meetingTimes":["$secondTime"]}"""
                    }.andExpect { status { isOk() } }
                }
            }
            When("다른 응답자 없이 확정한 투표를 만든 관리자가 회원 탈퇴로 모든 모임에서 나가면") {
                Then("확정된 투표 현황을 계속 조회할 수 있다") {
                    val meetingId = checkNotNull(meetingRepository.save(Meeting(name = "모아모아", inviteCode = "VOTE0008")).id)
                    memberRepository.save(Member(meetingId = meetingId, userId = USER_ID, role = MemberRole.ADMIN))
                    memberRepository.save(Member(meetingId = meetingId, userId = OTHER_USER_ID, role = MemberRole.ADMIN))
                    val scheduleId = createdVoteScheduleId(meetingId)
                    mockMvc.put("/v1/meetings/$meetingId/schedules/$scheduleId/votes/me") {
                        header(HttpHeaders.AUTHORIZATION, bearer())
                        contentType = MediaType.APPLICATION_JSON
                        content = """{"meetingTimes":["$firstTime"]}"""
                    }.andExpect { status { isOk() } }
                    mockMvc.post("/v1/meetings/$meetingId/schedules/$scheduleId/confirmation") {
                        header(HttpHeaders.AUTHORIZATION, bearer())
                        contentType = MediaType.APPLICATION_JSON
                        content = """{"meetingTime":"$firstTime"}"""
                    }.andExpect { status { isOk() } }

                    transactionTemplate.executeWithoutResult { memberService.leaveAllMeetings(USER_ID) }

                    mockMvc.get("/v1/meetings/$meetingId/schedules/$scheduleId/candidates") {
                        header(HttpHeaders.AUTHORIZATION, bearer(OTHER_USER_ID))
                    }.andExpect {
                        status { isOk() }
                        jsonPath("$.data.status") { value("CONFIRMED") }
                        jsonPath("$.data.candidates.length()") { value(2) }
                        jsonPath("$.data.candidates[0].availableCount") { value(0) }
                        jsonPath("$.data.respondedCount") { value(0) }
                    }
                    mockMvc.get("/v1/meetings/$meetingId/schedules/$scheduleId/vote-responses") {
                        header(HttpHeaders.AUTHORIZATION, bearer(OTHER_USER_ID))
                    }.andExpect {
                        status { isOk() }
                        jsonPath("$.data.memberCount") { value(1) }
                    }
                }
            }
        }
    }

    // 기본 요청 사용자가 5-1로 투표를 만들고 일정 ID 반환
    private fun createdVoteScheduleId(meetingId: Long): Long {
        val deadline = OffsetDateTime.now(ZoneOffset.UTC).plusDays(1).truncatedTo(ChronoUnit.SECONDS)
        val result = mockMvc.post("/v1/meetings/$meetingId/schedule-votes") {
            header(HttpHeaders.AUTHORIZATION, bearer())
            contentType = MediaType.APPLICATION_JSON
            content = """{"title":"11월 정기 모임","voteDeadlineAt":"$deadline","meetingTimes":["$firstTime","$secondTime"]}"""
        }.andExpect { status { isCreated() } }.andReturn()
        return JsonPath.read<Int>(result.response.contentAsString, "$.data.scheduleId").toLong()
    }

    // 요청 사용자의 액세스 토큰으로 만든 Authorization 헤더 값
    private fun bearer(userId: Long = USER_ID): String = "Bearer ${jwtTokenProvider.createAccessToken(userId)}"

    companion object {
        // 기본 요청 사용자 (bearer()의 기본값)
        private const val USER_ID = 1L
        private const val OTHER_USER_ID = 2L
    }
}
