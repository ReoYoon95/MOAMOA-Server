package com.teamani.moamoa.member

import com.teamani.moamoa.meeting.entity.Meeting
import com.teamani.moamoa.meeting.repository.MeetingRepository
import com.teamani.moamoa.member.entity.Member
import com.teamani.moamoa.member.entity.MemberRole
import com.teamani.moamoa.member.repository.MemberRepository
import com.teamani.moamoa.member.service.MemberOwnerInitializer
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import java.util.UUID

// 실제 DB에서 서버 시작 시 메인 관리자 보정(P1 이전 데이터): 메인 관리자가 없는 모임만, 가장 먼저 들어온 부관리자를 메인 관리자로
@SpringBootTest
@ActiveProfiles("test")
class MemberOwnerInitializerIntegrationTests : BehaviorSpec() {

    override fun extensions() = listOf(SpringExtension)

    @Autowired lateinit var memberOwnerInitializer: MemberOwnerInitializer
    @Autowired lateinit var meetingRepository: MeetingRepository
    @Autowired lateinit var memberRepository: MemberRepository

    init {
        // 다른 테스트가 같은 H2 DB의 모임·구성원 수를 확인하므로 저장한 데이터 정리
        afterTest {
            memberRepository.deleteAll()
            meetingRepository.deleteAll()
        }

        Given("P1 이전 모임(부관리자만), 이미 메인 관리자가 있는 모임, 관리자가 없는 모임이 있을 때") {
            When("시작 시 보정을 두 번 실행하면") {
                Then("메인 관리자가 없는 모임만 가장 먼저 들어온 부관리자가 메인 관리자가 되고, 두 번째 실행은 아무것도 바꾸지 않는다") {
                    val legacy = savedMeeting()
                    val firstAdmin = savedMember(legacy, 9901L, MemberRole.ADMIN)
                    val laterAdmin = savedMember(legacy, 9902L, MemberRole.ADMIN)
                    val legacyMember = savedMember(legacy, 9903L, MemberRole.MEMBER)

                    val withOwner = savedMeeting()
                    val owner = savedMember(withOwner, 9904L, MemberRole.OWNER)
                    val subAdmin = savedMember(withOwner, 9905L, MemberRole.ADMIN)

                    val noAdmin = savedMeeting()
                    val onlyMember = savedMember(noAdmin, 9906L, MemberRole.MEMBER)

                    memberOwnerInitializer.run(DefaultApplicationArguments())
                    memberOwnerInitializer.run(DefaultApplicationArguments())

                    roleOf(firstAdmin) shouldBe MemberRole.OWNER
                    roleOf(laterAdmin) shouldBe MemberRole.ADMIN
                    roleOf(legacyMember) shouldBe MemberRole.MEMBER
                    roleOf(owner) shouldBe MemberRole.OWNER
                    roleOf(subAdmin) shouldBe MemberRole.ADMIN
                    roleOf(onlyMember) shouldBe MemberRole.MEMBER
                }
            }
        }
    }

    private fun savedMeeting(): Long =
        checkNotNull(meetingRepository.save(Meeting(name = "모아모아", inviteCode = UUID.randomUUID().toString().take(8))).id)

    private fun savedMember(meetingId: Long, userId: Long, role: MemberRole): Long =
        checkNotNull(memberRepository.save(Member(meetingId = meetingId, userId = userId, role = role)).id)

    private fun roleOf(memberId: Long): MemberRole = memberRepository.findById(memberId).orElseThrow().role
}
