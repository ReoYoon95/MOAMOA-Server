package com.teamani.moamoa.member

import com.teamani.moamoa.global.exception.ApiException
import com.teamani.moamoa.global.exception.ErrorCode
import com.teamani.moamoa.meeting.entity.Meeting
import com.teamani.moamoa.meeting.repository.MeetingRepository
import com.teamani.moamoa.meeting.service.MeetingService
import com.teamani.moamoa.member.dto.MemberRoleUpdateRequest
import com.teamani.moamoa.member.entity.Member
import com.teamani.moamoa.member.entity.MemberRole
import com.teamani.moamoa.member.repository.MemberRepository
import com.teamani.moamoa.member.service.MemberService
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.mockito.ArgumentMatchers.anyCollection
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.reset
import org.mockito.stubbing.Answer
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

// 실제 트랜잭션·DB에서 메인 관리자 넘기기가 다른 넘기기·모임 삭제와 동시에 들어올 때 구성원 잠금으로 순서대로 처리되는지 검증
@SpringBootTest
@ActiveProfiles("test")
class MemberRoleConcurrencyTests : BehaviorSpec() {

    override fun extensions() = listOf(SpringExtension)

    @Autowired lateinit var memberService: MemberService
    @Autowired lateinit var meetingRepository: MeetingRepository
    @Autowired lateinit var meetingService: MeetingService

    // 요청을 원하는 시점에 멈춰 경합 순서를 재현하기 위해 spy 사용
    @MockitoSpyBean lateinit var memberRepository: MemberRepository

    init {
        afterTest {
            reset(memberRepository)
            memberRepository.deleteAll()
            meetingRepository.deleteAll()
        }

        Given("메인 관리자와 일반 구성원 두 명이 있는 모임에서") {
            When("메인 관리자가 두 구성원에게 거의 동시에 메인 관리자를 넘기면") {
                Then("뒤 요청은 앞 요청이 끝날 때까지 기다린 뒤 이미 ADMIN이 되어 403이고 메인 관리자는 1명이다") {
                    val saved = savedMeeting()
                    // 앞 요청이 요청자·대상을 잠근 직후 멈춤
                    val pause = Pause()
                    doAnswer(afterReal(memberRepository, pause::hold))
                        .`when`(memberRepository).findAllByMeetingIdAndIdInForUpdate(anyLong(), anyCollection())
                    val executor = Executors.newFixedThreadPool(2)

                    try {
                        val first = executor.start {
                            memberService.changeRole(saved.meetingId, saved.firstMemberId, OWNER_USER_ID, MemberRoleUpdateRequest(role = "OWNER"))
                        }
                        pause.awaitPaused()
                        val second = executor.start {
                            memberService.changeRole(saved.meetingId, saved.secondMemberId, OWNER_USER_ID, MemberRoleUpdateRequest(role = "OWNER"))
                        }

                        shouldThrow<TimeoutException> { second.get(WAIT_MILLIS, TimeUnit.MILLISECONDS) }
                        pause.release()

                        first.get(10, TimeUnit.SECONDS).shouldBeNull()
                        (second.get(10, TimeUnit.SECONDS) as ApiException).errorCode shouldBe ErrorCode.FORBIDDEN
                    } finally {
                        pause.release()
                        executor.shutdownNow()
                    }
                    memberRepository.findById(saved.firstMemberId).orElseThrow().role shouldBe MemberRole.OWNER
                    memberRepository.findById(saved.secondMemberId).orElseThrow().role shouldBe MemberRole.MEMBER
                    memberRepository.findById(saved.ownerId).orElseThrow().role shouldBe MemberRole.ADMIN
                }
            }

            When("메인 관리자 넘기기가 잠금을 얻은 뒤 같은 메인 관리자가 모임 삭제를 요청하면") {
                Then("삭제는 넘기기가 끝날 때까지 기다린 뒤 요청자가 ADMIN이 되어 403이고 모임은 그대로 남는다") {
                    val saved = savedMeeting()
                    // 넘기기가 요청자·대상을 잠근 직후 멈춤
                    val pause = Pause()
                    doAnswer(afterReal(memberRepository, pause::hold))
                        .`when`(memberRepository).findAllByMeetingIdAndIdInForUpdate(anyLong(), anyCollection())
                    val executor = Executors.newFixedThreadPool(2)

                    try {
                        val transfer = executor.start {
                            memberService.changeRole(saved.meetingId, saved.firstMemberId, OWNER_USER_ID, MemberRoleUpdateRequest(role = "OWNER"))
                        }
                        pause.awaitPaused()
                        val delete = executor.start { meetingService.deleteMeeting(saved.meetingId, OWNER_USER_ID) }

                        shouldThrow<TimeoutException> { delete.get(WAIT_MILLIS, TimeUnit.MILLISECONDS) }
                        pause.release()

                        transfer.get(10, TimeUnit.SECONDS).shouldBeNull()
                        (delete.get(10, TimeUnit.SECONDS) as ApiException).errorCode shouldBe ErrorCode.FORBIDDEN
                    } finally {
                        pause.release()
                        executor.shutdownNow()
                    }
                    meetingRepository.findById(saved.meetingId).orElseThrow().endedAt.shouldBeNull()
                    memberRepository.findById(saved.firstMemberId).orElseThrow().role shouldBe MemberRole.OWNER
                }
            }

            When("모임 삭제가 잠금을 얻은 뒤 같은 메인 관리자가 메인 관리자 넘기기를 요청하면") {
                Then("넘기기는 삭제가 끝날 때까지 기다린 뒤 모임이 없어 404이고 역할은 그대로다") {
                    val saved = savedMeeting()
                    // 삭제가 요청자를 잠근 직후 멈춤
                    val pause = Pause()
                    doAnswer(afterReal(memberRepository, pause::hold))
                        .`when`(memberRepository).findByMeetingIdAndUserIdForUpdate(anyLong(), anyLong())
                    val executor = Executors.newFixedThreadPool(2)

                    try {
                        val delete = executor.start { meetingService.deleteMeeting(saved.meetingId, OWNER_USER_ID) }
                        pause.awaitPaused()
                        val transfer = executor.start {
                            memberService.changeRole(saved.meetingId, saved.firstMemberId, OWNER_USER_ID, MemberRoleUpdateRequest(role = "OWNER"))
                        }

                        shouldThrow<TimeoutException> { transfer.get(WAIT_MILLIS, TimeUnit.MILLISECONDS) }
                        pause.release()

                        delete.get(10, TimeUnit.SECONDS).shouldBeNull()
                        (transfer.get(10, TimeUnit.SECONDS) as ApiException).errorCode shouldBe ErrorCode.NOT_FOUND
                    } finally {
                        pause.release()
                        executor.shutdownNow()
                    }
                    meetingRepository.findById(saved.meetingId).orElseThrow().endedAt.shouldNotBeNull()
                    memberRepository.findById(saved.ownerId).orElseThrow().role shouldBe MemberRole.OWNER
                    memberRepository.findById(saved.firstMemberId).orElseThrow().role shouldBe MemberRole.MEMBER
                }
            }
        }
    }

    private data class SavedMeeting(val meetingId: Long, val ownerId: Long, val firstMemberId: Long, val secondMemberId: Long)

    // 메인 관리자(OWNER_USER_ID)와 일반 구성원 2명이 있는 모임 저장
    private fun savedMeeting(): SavedMeeting {
        val meetingId = checkNotNull(meetingRepository.save(Meeting(name = "모아모아", inviteCode = UUID.randomUUID().toString().take(8))).id)
        fun save(userId: Long, role: MemberRole) = checkNotNull(memberRepository.save(Member(meetingId = meetingId, userId = userId, role = role)).id)
        return SavedMeeting(
            meetingId = meetingId,
            ownerId = save(OWNER_USER_ID, MemberRole.OWNER),
            firstMemberId = save(FIRST_MEMBER_USER_ID, MemberRole.MEMBER),
            secondMemberId = save(SECOND_MEMBER_USER_ID, MemberRole.MEMBER)
        )
    }

    // 실제 Repository 메서드 호출 후 끼워 넣은 동작 실행 (잠금을 얻은 직후 멈추기 위해 사용)
    private fun afterReal(spy: Any, action: () -> Unit) = Answer { invocation ->
        mockingDetails(spy).mockCreationSettings.defaultAnswer.answer(invocation).also { action() }
    }

    // 첫 호출만 멈추고, 테스트가 해제할 때까지 대기 (잠금을 쥔 채 멈추므로 H2 잠금 대기 2초 안에 해제)
    private class Pause {
        private val paused = CountDownLatch(1)
        private val released = CountDownLatch(1)
        private val first = AtomicBoolean(true)

        fun hold() {
            if (first.getAndSet(false)) {
                paused.countDown()
                released.await(5, TimeUnit.SECONDS)
            }
        }

        fun awaitPaused() {
            paused.await(5, TimeUnit.SECONDS) shouldBe true
        }

        fun release() = released.countDown()
    }

    // 작업을 비동기로 실행하고 작업에서 발생한 예외(성공이면 null) 반환
    private fun ExecutorService.start(task: () -> Any?): Future<Throwable?> =
        submit(Callable { runCatching { task() }.exceptionOrNull() })

    companion object {
        private const val OWNER_USER_ID = 9721L
        private const val FIRST_MEMBER_USER_ID = 9722L
        private const val SECOND_MEMBER_USER_ID = 9723L

        // 다른 요청을 기다리는 시간 (H2 잠금 대기 2초보다 짧게)
        private const val WAIT_MILLIS = 500L
    }
}
