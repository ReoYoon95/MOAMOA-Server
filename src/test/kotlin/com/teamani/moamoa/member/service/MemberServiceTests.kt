package com.teamani.moamoa.member.service

import com.teamani.moamoa.attendance.repository.AttendanceRepository
import com.teamani.moamoa.global.exception.ApiException
import com.teamani.moamoa.global.exception.ErrorCode
import com.teamani.moamoa.meeting.repository.MeetingRepository
import com.teamani.moamoa.member.entity.Member
import com.teamani.moamoa.member.entity.MemberRole
import com.teamani.moamoa.member.repository.MemberRepository
import com.teamani.moamoa.notice.repository.NoticeReadRepository
import com.teamani.moamoa.schedule.repository.ScheduleResponseRepository
import com.teamani.moamoa.settlement.repository.SettlementMemberRepository
import com.teamani.moamoa.user.entity.AppUser
import com.teamani.moamoa.user.entity.ProfileColor
import com.teamani.moamoa.user.repository.AppUserRepository
import com.teamani.moamoa.vote.repository.VoteSelectionRepository
import com.teamani.moamoa.vote.repository.VoteSubmissionRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.`when`
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.reset
import org.mockito.Mockito.verify
import java.time.OffsetDateTime

class MemberServiceTests : BehaviorSpec({

    val meetingRepository: MeetingRepository = mock(MeetingRepository::class.java)
    val memberRepository: MemberRepository = mock(MemberRepository::class.java)
    val voteSelectionRepository: VoteSelectionRepository = mock(VoteSelectionRepository::class.java)
    val voteSubmissionRepository: VoteSubmissionRepository = mock(VoteSubmissionRepository::class.java)
    val attendanceRepository: AttendanceRepository = mock(AttendanceRepository::class.java)
    val noticeReadRepository: NoticeReadRepository = mock(NoticeReadRepository::class.java)
    val appUserRepository: AppUserRepository = mock(AppUserRepository::class.java)
    val scheduleResponseRepository: ScheduleResponseRepository = mock(ScheduleResponseRepository::class.java)
    val settlementMemberRepository: SettlementMemberRepository = mock(SettlementMemberRepository::class.java)
    val memberService = MemberService(
        meetingRepository,
        memberRepository,
        voteSelectionRepository,
        voteSubmissionRepository,
        attendanceRepository,
        noticeReadRepository,
        appUserRepository,
        scheduleResponseRepository,
        settlementMemberRepository
    )

    val meetingId = 1L
    val adminUserId = 10L
    val memberUserId = 20L
    val outsiderUserId = 30L
    val admin = Member(meetingId = meetingId, userId = adminUserId, role = MemberRole.ADMIN, id = 100L)
    val member = Member(meetingId = meetingId, userId = memberUserId, role = MemberRole.MEMBER, id = 200L)
    val ownerUserId = 40L
    val owner = Member(meetingId = meetingId, userId = ownerUserId, role = MemberRole.OWNER, id = 400L)

    beforeTest {
        reset(
            meetingRepository,
            memberRepository,
            voteSelectionRepository,
            voteSubmissionRepository,
            attendanceRepository,
            noticeReadRepository
        )
        `when`(meetingRepository.existsByIdAndEndedAtIsNull(meetingId)).thenReturn(true)
        `when`(memberRepository.findByMeetingIdAndUserId(meetingId, adminUserId)).thenReturn(admin)
        `when`(memberRepository.findByMeetingIdAndUserId(meetingId, memberUserId)).thenReturn(member)
        `when`(memberRepository.findByMeetingIdAndUserIdForUpdate(meetingId, adminUserId)).thenReturn(admin)
        `when`(memberRepository.findByMeetingIdAndUserIdForUpdate(meetingId, memberUserId)).thenReturn(member)
        `when`(memberRepository.findByMeetingIdAndUserIdForUpdate(meetingId, ownerUserId)).thenReturn(owner)
    }

    Given("모임 구성원 권한을 검증할 때") {
        When("모임이 없거나 삭제되었으면") {
            Then("404 NOT_FOUND 예외가 발생한다") {
                `when`(meetingRepository.existsByIdAndEndedAtIsNull(meetingId)).thenReturn(false)

                shouldThrow<ApiException> {
                    memberService.validateMember(meetingId, memberUserId)
                }.errorCode shouldBe ErrorCode.NOT_FOUND
            }
        }
        When("모임 구성원이 아니면") {
            Then("403 FORBIDDEN 예외가 발생한다") {
                shouldThrow<ApiException> {
                    memberService.validateMember(meetingId, outsiderUserId)
                }.errorCode shouldBe ErrorCode.FORBIDDEN
            }
        }
        When("모임 구성원이면") {
            Then("구성원 정보를 반환한다") {
                memberService.validateMember(meetingId, memberUserId) shouldBe member
            }
        }
    }

    Given("모임 관리자 권한을 검증할 때") {
        When("구성원이 MEMBER이면") {
            Then("403 FORBIDDEN 예외가 발생한다") {
                shouldThrow<ApiException> {
                    memberService.validateAdmin(meetingId, memberUserId)
                }.errorCode shouldBe ErrorCode.FORBIDDEN
            }
        }
        When("구성원이 ADMIN이면") {
            Then("구성원 정보를 반환한다") {
                memberService.validateAdmin(meetingId, adminUserId) shouldBe admin
            }
        }
    }

    Given("구성원 목록을 조회할 때") {
        When("모임 구성원이 요청하면") {
            Then("구성원 id·실제 이름·프로필 색·role 목록을 반환한다") {
                `when`(memberRepository.findAllByMeetingIdOrderByIdAsc(meetingId)).thenReturn(listOf(admin, member))
                `when`(appUserRepository.findAllById(listOf(adminUserId, memberUserId))).thenReturn(
                    listOf(
                        AppUser(id = adminUserId, name = "김모아", email = "a@moamoa.test", password = "pw", profileColor = ProfileColor.DARK, termsAgreedAt = OffsetDateTime.now()),
                        AppUser(id = memberUserId, name = "이모아", email = "b@moamoa.test", password = "pw", termsAgreedAt = OffsetDateTime.now())
                    )
                )

                val response = memberService.getMembers(meetingId, memberUserId)

                response.members shouldHaveSize 2
                response.members[0].memberId shouldBe 100L
                response.members[0].role shouldBe MemberRole.ADMIN
                response.members[0].userName shouldBe "김모아"
                response.members[0].profileColor shouldBe ProfileColor.DARK
                response.members[1].userName shouldBe "이모아"
                response.members[1].profileColor shouldBe ProfileColor.LIGHT_BLUE
                response.members[1].memberId shouldBe 200L
                response.members[1].role shouldBe MemberRole.MEMBER
            }
        }
    }

    Given("모임을 탈퇴할 때") {
        When("MEMBER가 요청하면") {
            Then("투표 선택·제출 기록, 출석 기록, 공지 읽음 기록을 먼저 삭제한 뒤 구성원 정보를 삭제하고 meetingId를 반환한다") {
                val response = memberService.leaveMeeting(meetingId, memberUserId)

                response.meetingId shouldBe meetingId
                val order = inOrder(
                    voteSelectionRepository,
                    voteSubmissionRepository,
                    attendanceRepository,
                    noticeReadRepository,
                    memberRepository
                )
                order.verify(voteSelectionRepository).deleteAllByMemberId(200L)
                order.verify(voteSubmissionRepository).deleteAllByMemberId(200L)
                order.verify(attendanceRepository).deleteAllByMemberId(200L)
                order.verify(noticeReadRepository).deleteAllByMemberId(200L)
                order.verify(memberRepository).delete(member)
            }
        }
        When("ADMIN(부관리자)이 요청하면") {
            Then("구성원 정보를 삭제하고 meetingId를 반환한다") {
                memberService.leaveMeeting(meetingId, adminUserId).meetingId shouldBe meetingId
                verify(memberRepository).delete(admin)
            }
        }
        When("OWNER가 요청하면") {
            Then("422 UNPROCESSABLE_ENTITY 예외가 발생하고 구성원 정보와 투표 선택·제출, 출석, 공지 읽음 기록은 유지된다") {
                shouldThrow<ApiException> {
                    memberService.leaveMeeting(meetingId, ownerUserId)
                }.errorCode shouldBe ErrorCode.UNPROCESSABLE_ENTITY
                verify(voteSelectionRepository, never()).deleteAllByMemberId(anyLong())
                verify(voteSubmissionRepository, never()).deleteAllByMemberId(anyLong())
                verify(attendanceRepository, never()).deleteAllByMemberId(anyLong())
                verify(noticeReadRepository, never()).deleteAllByMemberId(anyLong())
                verify(memberRepository, never()).delete(any(Member::class.java))
            }
        }
    }
})
