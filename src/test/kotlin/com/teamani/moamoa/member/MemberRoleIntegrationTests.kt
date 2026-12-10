package com.teamani.moamoa.member

import com.teamani.moamoa.global.exception.ApiException
import com.teamani.moamoa.global.exception.ErrorCode
import com.teamani.moamoa.meeting.entity.Meeting
import com.teamani.moamoa.meeting.repository.MeetingRepository
import com.teamani.moamoa.member.dto.MemberRoleUpdateRequest
import com.teamani.moamoa.member.entity.Member
import com.teamani.moamoa.member.entity.MemberRole
import com.teamani.moamoa.member.repository.MemberRepository
import com.teamani.moamoa.member.service.MemberService
import com.teamani.moamoa.schedule.repository.ScheduleRepository
import com.teamani.moamoa.vote.dto.VoteConfirmRequest
import com.teamani.moamoa.vote.dto.VoteCreateRequest
import com.teamani.moamoa.vote.repository.VoteRepository
import com.teamani.moamoa.vote.service.VoteService
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import java.time.OffsetDateTime
import java.util.UUID

// 실제 트랜잭션·DB에서 구성원 역할 변경(9-1)의 임명·해임·메인 관리자 넘기기와 권한·대상 검증
@SpringBootTest
@ActiveProfiles("test")
class MemberRoleIntegrationTests : BehaviorSpec() {

    override fun extensions() = listOf(SpringExtension)

    @Autowired lateinit var memberService: MemberService
    @Autowired lateinit var meetingRepository: MeetingRepository
    @Autowired lateinit var memberRepository: MemberRepository
    @Autowired lateinit var voteService: VoteService
    @Autowired lateinit var voteRepository: VoteRepository
    @Autowired lateinit var scheduleRepository: ScheduleRepository

    init {
        // 다른 테스트가 같은 H2 DB의 모임·구성원 수를 확인하므로 저장한 데이터 정리
        afterTest {
            voteRepository.deleteAll()
            scheduleRepository.deleteAll()
            memberRepository.deleteAll()
            meetingRepository.deleteAll()
        }

        Given("메인 관리자·부관리자·일반 구성원이 있는 모임에서") {
            When("메인 관리자가 일반 구성원을 ADMIN으로 바꾸면") {
                Then("부관리자로 임명되고 메인 관리자는 그대로다") {
                    val saved = savedMeeting()

                    val response = memberService.changeRole(saved.meetingId, saved.memberId, OWNER_USER_ID, request("ADMIN"))

                    response.role shouldBe MemberRole.ADMIN
                    response.myRole shouldBe MemberRole.OWNER
                    roleOf(saved.memberId) shouldBe MemberRole.ADMIN
                }
            }
            When("메인 관리자가 부관리자를 MEMBER로 바꾸면") {
                Then("일반 구성원으로 해임된다") {
                    val saved = savedMeeting()

                    memberService.changeRole(saved.meetingId, saved.adminId, OWNER_USER_ID, request("MEMBER"))

                    roleOf(saved.adminId) shouldBe MemberRole.MEMBER
                }
            }
            When("메인 관리자가 일반 구성원을 OWNER로 바꾸면") {
                Then("메인 관리자가 넘어가고 넘긴 사람은 ADMIN이 되어 OWNER는 1명이다") {
                    val saved = savedMeeting()

                    val response = memberService.changeRole(saved.meetingId, saved.memberId, OWNER_USER_ID, request("OWNER"))

                    response.role shouldBe MemberRole.OWNER
                    response.myRole shouldBe MemberRole.ADMIN
                    roleOf(saved.memberId) shouldBe MemberRole.OWNER
                    roleOf(saved.ownerId) shouldBe MemberRole.ADMIN
                    ownerCount(saved.meetingId) shouldBe 1
                }
            }
            When("이미 같은 역할로 바꾸면") {
                Then("바꾸지 않고 성공한다") {
                    val saved = savedMeeting()

                    val response = memberService.changeRole(saved.meetingId, saved.adminId, OWNER_USER_ID, request("ADMIN"))

                    response.role shouldBe MemberRole.ADMIN
                    roleOf(saved.adminId) shouldBe MemberRole.ADMIN
                }
            }
            When("메인 관리자가 자기 자신을 대상으로 요청하면") {
                Then("422이고 역할은 바뀌지 않는다") {
                    val saved = savedMeeting()

                    errorOf { memberService.changeRole(saved.meetingId, saved.ownerId, OWNER_USER_ID, request("ADMIN")) } shouldBe
                        ErrorCode.UNPROCESSABLE_ENTITY
                    roleOf(saved.ownerId) shouldBe MemberRole.OWNER
                }
            }
            When("부관리자가 요청하면") {
                Then("403이고 대상 역할은 바뀌지 않는다") {
                    val saved = savedMeeting()

                    errorOf { memberService.changeRole(saved.meetingId, saved.memberId, ADMIN_USER_ID, request("ADMIN")) } shouldBe
                        ErrorCode.FORBIDDEN
                    roleOf(saved.memberId) shouldBe MemberRole.MEMBER
                }
            }
            When("모임 구성원이 아닌 사용자가 요청하면") {
                Then("403이다") {
                    val saved = savedMeeting()

                    errorOf { memberService.changeRole(saved.meetingId, saved.memberId, OUTSIDER_USER_ID, request("ADMIN")) } shouldBe
                        ErrorCode.FORBIDDEN
                }
            }
            When("대상이 다른 모임의 구성원이거나 없으면") {
                Then("404이다") {
                    val saved = savedMeeting()
                    val other = savedMeeting()

                    errorOf { memberService.changeRole(saved.meetingId, other.memberId, OWNER_USER_ID, request("ADMIN")) } shouldBe
                        ErrorCode.NOT_FOUND
                    errorOf { memberService.changeRole(saved.meetingId, Long.MAX_VALUE, OWNER_USER_ID, request("ADMIN")) } shouldBe
                        ErrorCode.NOT_FOUND
                    roleOf(other.memberId) shouldBe MemberRole.MEMBER
                }
            }
            When("모임이 삭제되었으면") {
                Then("404이다") {
                    val saved = savedMeeting()
                    meetingRepository.findById(saved.meetingId).orElseThrow().also { it.end() }.let { meetingRepository.save(it) }

                    errorOf { memberService.changeRole(saved.meetingId, saved.memberId, OWNER_USER_ID, request("ADMIN")) } shouldBe
                        ErrorCode.NOT_FOUND
                }
            }
        }

        // 투표 후보는 투표를 만든 관리자의 투표 행으로만 저장되므로, 그 사람이 나가면 후보가 함께 지워질 수 있음
        Given("부관리자가 투표 중인 일정을 만들고 아직 아무도 투표하지 않았을 때") {
            When("메인 관리자가 그 부관리자를 MEMBER로 해임하려 한 뒤 그 사람이 모임을 나가려 하면") {
                Then("투표 후보는 지워지지 않는다") {
                    val saved = savedMeeting()
                    val candidates = listOf(
                        OffsetDateTime.parse("2099-10-11T19:00:00+09:00"),
                        OffsetDateTime.parse("2099-10-12T19:00:00+09:00")
                    )
                    val scheduleId = voteService.createVote(
                        saved.meetingId,
                        ADMIN_USER_ID,
                        VoteCreateRequest(title = "정기 모임", voteDeadlineAt = OffsetDateTime.now().plusDays(1), meetingTimes = candidates)
                    ).scheduleId

                    runCatching { memberService.changeRole(saved.meetingId, saved.adminId, OWNER_USER_ID, request("MEMBER")) }
                    runCatching { memberService.leaveMeeting(saved.meetingId, ADMIN_USER_ID) }

                    voteService.getVote(saved.meetingId, OWNER_USER_ID, scheduleId).candidates.size shouldBe candidates.size
                }
            }
            When("메인 관리자가 그 부관리자를 MEMBER로 해임하면") {
                Then("422이고 역할은 ADMIN 그대로다") {
                    val saved = savedMeeting()
                    savedVote(saved.meetingId)

                    errorOf { memberService.changeRole(saved.meetingId, saved.adminId, OWNER_USER_ID, request("MEMBER")) } shouldBe
                        ErrorCode.UNPROCESSABLE_ENTITY
                    roleOf(saved.adminId) shouldBe MemberRole.ADMIN
                }
            }
            When("투표를 확정한 뒤 해임하면") {
                Then("일반 구성원으로 해임된다") {
                    val saved = savedMeeting()
                    val scheduleId = savedVote(saved.meetingId)
                    voteService.confirmVote(saved.meetingId, OWNER_USER_ID, scheduleId, VoteConfirmRequest(meetingTime = VOTE_TIME))

                    memberService.changeRole(saved.meetingId, saved.adminId, OWNER_USER_ID, request("MEMBER"))

                    roleOf(saved.adminId) shouldBe MemberRole.MEMBER
                }
            }
            When("메인 관리자가 그 부관리자에게 메인 관리자를 넘기면") {
                Then("해임이 아니므로 넘어간다") {
                    val saved = savedMeeting()
                    savedVote(saved.meetingId)

                    memberService.changeRole(saved.meetingId, saved.adminId, OWNER_USER_ID, request("OWNER"))

                    roleOf(saved.adminId) shouldBe MemberRole.OWNER
                    roleOf(saved.ownerId) shouldBe MemberRole.ADMIN
                }
            }
        }
    }

    private data class SavedMeeting(val meetingId: Long, val ownerId: Long, val adminId: Long, val memberId: Long)

    // 메인 관리자(OWNER_USER_ID)·부관리자(ADMIN_USER_ID)·일반 구성원(MEMBER_USER_ID)이 있는 모임 저장
    private fun savedMeeting(): SavedMeeting {
        val meetingId = checkNotNull(meetingRepository.save(Meeting(name = "모아모아", inviteCode = UUID.randomUUID().toString().take(8))).id)
        fun save(userId: Long, role: MemberRole) = checkNotNull(memberRepository.save(Member(meetingId = meetingId, userId = userId, role = role)).id)
        return SavedMeeting(
            meetingId = meetingId,
            ownerId = save(OWNER_USER_ID, MemberRole.OWNER),
            adminId = save(ADMIN_USER_ID, MemberRole.ADMIN),
            memberId = save(MEMBER_USER_ID, MemberRole.MEMBER)
        )
    }

    // 부관리자(ADMIN_USER_ID)가 후보 1개로 만든 투표 중인 일정
    private fun savedVote(meetingId: Long): Long =
        voteService.createVote(
            meetingId,
            ADMIN_USER_ID,
            VoteCreateRequest(title = "정기 모임", voteDeadlineAt = OffsetDateTime.now().plusDays(1), meetingTimes = listOf(VOTE_TIME))
        ).scheduleId

    private fun request(role: String) = MemberRoleUpdateRequest(role = role)

    private fun roleOf(memberId: Long): MemberRole = memberRepository.findById(memberId).orElseThrow().role

    private fun ownerCount(meetingId: Long): Int =
        memberRepository.findAllByMeetingIdOrderByIdAsc(meetingId).count { it.role == MemberRole.OWNER }

    private fun errorOf(block: () -> Any?): ErrorCode = shouldThrow<ApiException> { block() }.errorCode

    companion object {
        private const val OWNER_USER_ID = 9711L
        private const val ADMIN_USER_ID = 9712L
        private const val MEMBER_USER_ID = 9713L
        private const val OUTSIDER_USER_ID = 9714L
        private val VOTE_TIME: OffsetDateTime = OffsetDateTime.parse("2099-10-11T19:00:00+09:00")
    }
}
