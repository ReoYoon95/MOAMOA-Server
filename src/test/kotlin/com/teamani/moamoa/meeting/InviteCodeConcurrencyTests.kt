package com.teamani.moamoa.meeting

import com.teamani.moamoa.global.exception.ApiException
import com.teamani.moamoa.global.exception.ErrorCode
import com.teamani.moamoa.meeting.dto.MeetingInviteCodeResponse
import com.teamani.moamoa.meeting.dto.MeetingUpdateRequest
import com.teamani.moamoa.meeting.dto.MeetingUpdateResponse
import com.teamani.moamoa.meeting.entity.Meeting
import com.teamani.moamoa.meeting.repository.MeetingRepository
import com.teamani.moamoa.meeting.service.MeetingService
import com.teamani.moamoa.member.dto.MemberRoleUpdateRequest
import com.teamani.moamoa.member.dto.MemberRoleUpdateResponse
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
import io.kotest.matchers.types.shouldBeInstanceOf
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
import java.util.Optional
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

// 실제 트랜잭션·DB에서 초대코드 재발급·비활성화가 다른 재발급·모임 수정·모임 삭제와 동시에 들어올 때 모임 잠금으로 차례대로 처리되어
// 나중에 처리된 요청이 앞의 결과를 되돌리지 않는지, 요청자가 해임되는 중이면 잠근 뒤 다시 확인해 403인지 검증
@SpringBootTest
@ActiveProfiles("test")
class InviteCodeConcurrencyTests : BehaviorSpec() {

    override fun extensions() = listOf(SpringExtension)

    @Autowired lateinit var meetingService: MeetingService
    @Autowired lateinit var memberService: MemberService

    // 요청을 원하는 시점에 멈춰 경합 순서를 재현하기 위해 spy 사용
    @MockitoSpyBean lateinit var meetingRepository: MeetingRepository
    @MockitoSpyBean lateinit var memberRepository: MemberRepository

    init {
        afterTest {
            reset(meetingRepository, memberRepository)
            memberRepository.deleteAll()
            meetingRepository.deleteAll()
        }

        Given("메인 관리자와 부관리자가 있는 모임에서") {
            When("두 관리자가 거의 동시에 초대코드를 재발급하면") {
                Then("뒤 요청은 앞 요청이 끝날 때까지 기다리고, 뒤 요청이 받은 코드만 남는다") {
                    val meetingId = savedMeeting("LOCK0001")
                    // 앞 요청이 모임을 잠근 직후 멈춤
                    val pause = pauseAfterMeetingLock()
                    val executor = Executors.newFixedThreadPool(2)

                    val secondCode = try {
                        val first = executor.start { meetingService.reissueInviteCode(meetingId, OWNER_USER_ID) }
                        pause.awaitPaused()
                        val second = executor.start { meetingService.reissueInviteCode(meetingId, ADMIN_USER_ID) }

                        shouldThrow<TimeoutException> { second.get(WAIT_MILLIS, TimeUnit.MILLISECONDS) }
                        pause.release()

                        first.get(10, TimeUnit.SECONDS).shouldBeInstanceOf<MeetingInviteCodeResponse>()
                        second.get(10, TimeUnit.SECONDS).shouldBeInstanceOf<MeetingInviteCodeResponse>().inviteCode
                    } finally {
                        pause.release()
                        executor.shutdownNow()
                    }
                    meetingRepository.findById(meetingId).orElseThrow().inviteCode shouldBe secondCode
                }
            }

            When("재발급이 모임을 잠근 사이 메인 관리자가 모임 이름을 수정하면") {
                Then("수정은 재발급이 끝날 때까지 기다리고, 끝난 뒤에도 재발급한 코드가 그대로 남는다") {
                    val meetingId = savedMeeting("LOCK0002")
                    val pause = pauseAfterMeetingLock()
                    val executor = Executors.newFixedThreadPool(2)

                    val reissuedCode = try {
                        val reissue = executor.start { meetingService.reissueInviteCode(meetingId, ADMIN_USER_ID) }
                        pause.awaitPaused()
                        val update = executor.start {
                            meetingService.updateMeeting(meetingId, OWNER_USER_ID, MeetingUpdateRequest(name = Optional.of("새 이름")))
                        }

                        shouldThrow<TimeoutException> { update.get(WAIT_MILLIS, TimeUnit.MILLISECONDS) }
                        pause.release()

                        update.get(10, TimeUnit.SECONDS).shouldNotBeNull()
                        reissue.get(10, TimeUnit.SECONDS).shouldBeInstanceOf<MeetingInviteCodeResponse>().inviteCode
                    } finally {
                        pause.release()
                        executor.shutdownNow()
                    }
                    val meeting = meetingRepository.findById(meetingId).orElseThrow()
                    meeting.name shouldBe "새 이름"
                    meeting.inviteCode shouldBe reissuedCode
                }
            }

            When("모임 삭제가 모임을 잠근 사이 재발급을 요청하면") {
                Then("재발급은 삭제가 끝날 때까지 기다린 뒤 404이고 초대코드는 바뀌지 않는다") {
                    val meetingId = savedMeeting("LOCK0003")
                    val pause = pauseAfterMeetingLock()
                    val executor = Executors.newFixedThreadPool(2)

                    try {
                        val delete = executor.start { meetingService.deleteMeeting(meetingId, OWNER_USER_ID) }
                        pause.awaitPaused()
                        val reissue = executor.start { meetingService.reissueInviteCode(meetingId, ADMIN_USER_ID) }

                        shouldThrow<TimeoutException> { reissue.get(WAIT_MILLIS, TimeUnit.MILLISECONDS) }
                        pause.release()

                        delete.get(10, TimeUnit.SECONDS).shouldNotBeNull()
                        val error = reissue.get(10, TimeUnit.SECONDS)
                        error.shouldBeInstanceOf<ApiException>()
                        error.errorCode shouldBe ErrorCode.NOT_FOUND
                    } finally {
                        pause.release()
                        executor.shutdownNow()
                    }
                    val meeting = meetingRepository.findById(meetingId).orElseThrow()
                    meeting.endedAt.shouldNotBeNull()
                    meeting.inviteCode shouldBe "LOCK0003"
                }
            }

            When("모임 수정이 모임을 잠근 사이 부관리자가 초대코드를 비활성화하면") {
                Then("비활성화는 수정이 끝날 때까지 기다리고, 끝난 뒤 수정한 이름과 비활성화가 모두 남는다") {
                    val meetingId = savedMeeting("LOCK0004")
                    val pause = pauseAfterMeetingLock()
                    val executor = Executors.newFixedThreadPool(2)

                    try {
                        val update = executor.start {
                            meetingService.updateMeeting(meetingId, OWNER_USER_ID, MeetingUpdateRequest(name = Optional.of("새 이름")))
                        }
                        pause.awaitPaused()
                        val disable = executor.start { meetingService.disableInviteCode(meetingId, ADMIN_USER_ID) }

                        shouldThrow<TimeoutException> { disable.get(WAIT_MILLIS, TimeUnit.MILLISECONDS) }
                        pause.release()

                        update.get(10, TimeUnit.SECONDS).shouldBeInstanceOf<MeetingUpdateResponse>()
                        disable.get(10, TimeUnit.SECONDS).shouldBeInstanceOf<MeetingInviteCodeResponse>()
                    } finally {
                        pause.release()
                        executor.shutdownNow()
                    }
                    val meeting = meetingRepository.findById(meetingId).orElseThrow()
                    meeting.name shouldBe "새 이름"
                    meeting.inviteCode.shouldBeNull()
                }
            }

            listOf<Pair<String, (Long) -> Any>>(
                "재발급" to { meetingId -> meetingService.reissueInviteCode(meetingId, ADMIN_USER_ID) },
                "비활성화" to { meetingId -> meetingService.disableInviteCode(meetingId, ADMIN_USER_ID) }
            ).forEach { (action, request) ->
                When("메인 관리자가 부관리자를 해임하는 사이 그 부관리자가 초대코드 $action 요청을 보내면") {
                    Then("$action 요청은 해임이 끝날 때까지 기다린 뒤 403이고 초대코드는 바뀌지 않는다") {
                        val meetingId = savedMeeting("LOCK0005")
                        val adminMemberId = checkNotNull(memberRepository.findByMeetingIdAndUserId(meetingId, ADMIN_USER_ID)?.id)
                        // 해임이 요청자·대상 구성원을 잠근 직후 멈춤
                        val pause = Pause()
                        doAnswer(afterReal(memberRepository, pause::hold))
                            .`when`(memberRepository).findAllByMeetingIdAndIdInForUpdate(anyLong(), anyCollection())
                        val executor = Executors.newFixedThreadPool(2)

                        try {
                            val demote = executor.start {
                                memberService.changeRole(meetingId, adminMemberId, OWNER_USER_ID, MemberRoleUpdateRequest(role = "MEMBER"))
                            }
                            pause.awaitPaused()
                            val invite = executor.start { request(meetingId) }

                            shouldThrow<TimeoutException> { invite.get(WAIT_MILLIS, TimeUnit.MILLISECONDS) }
                            pause.release()

                            demote.get(10, TimeUnit.SECONDS).shouldBeInstanceOf<MemberRoleUpdateResponse>()
                            val error = invite.get(10, TimeUnit.SECONDS)
                            error.shouldBeInstanceOf<ApiException>()
                            error.errorCode shouldBe ErrorCode.FORBIDDEN
                        } finally {
                            pause.release()
                            executor.shutdownNow()
                        }
                        meetingRepository.findById(meetingId).orElseThrow().inviteCode shouldBe "LOCK0005"
                    }
                }
            }
        }
    }

    // 메인 관리자·부관리자가 있는 모임 저장
    private fun savedMeeting(inviteCode: String): Long {
        val meetingId = checkNotNull(meetingRepository.save(Meeting(name = "모아모아", inviteCode = inviteCode)).id)
        memberRepository.save(Member(meetingId = meetingId, userId = OWNER_USER_ID, role = MemberRole.OWNER))
        memberRepository.save(Member(meetingId = meetingId, userId = ADMIN_USER_ID, role = MemberRole.ADMIN))
        return meetingId
    }

    // 첫 요청이 모임을 잠근 직후 멈추도록 설정
    private fun pauseAfterMeetingLock(): Pause {
        val pause = Pause()
        doAnswer(afterReal(meetingRepository, pause::hold)).`when`(meetingRepository).findByIdForUpdate(anyLong())
        return pause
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

    // 작업을 비동기로 실행하고 결과(예외가 나면 예외) 반환
    private fun ExecutorService.start(task: () -> Any?): Future<Any?> =
        submit(Callable { runCatching { task() }.getOrElse { it } })

    companion object {
        private const val OWNER_USER_ID = 9841L
        private const val ADMIN_USER_ID = 9842L

        // 다른 요청을 기다리는 시간 (H2 잠금 대기 2초보다 짧게)
        private const val WAIT_MILLIS = 500L
    }
}
