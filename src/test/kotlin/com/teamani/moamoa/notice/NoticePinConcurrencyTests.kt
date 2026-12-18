package com.teamani.moamoa.notice

import com.teamani.moamoa.meeting.entity.Meeting
import com.teamani.moamoa.meeting.repository.MeetingRepository
import com.teamani.moamoa.member.entity.Member
import com.teamani.moamoa.member.entity.MemberRole
import com.teamani.moamoa.member.repository.MemberRepository
import com.teamani.moamoa.notice.dto.NoticeCreateRequest
import com.teamani.moamoa.notice.repository.NoticeReadRepository
import com.teamani.moamoa.notice.repository.NoticeRepository
import com.teamani.moamoa.notice.service.NoticeService
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.reset
import org.mockito.stubbing.Answer
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

// 실제 트랜잭션·DB에서 두 관리자가 동시에 서로 다른 공지를 고정해도 모임 잠금으로 순서대로 처리되어 고정 공지가 1개인지 검증
@SpringBootTest
@ActiveProfiles("test")
class NoticePinConcurrencyTests : BehaviorSpec() {

    override fun extensions() = listOf(SpringExtension)

    @Autowired lateinit var noticeService: NoticeService
    @Autowired lateinit var noticeRepository: NoticeRepository
    @Autowired lateinit var noticeReadRepository: NoticeReadRepository
    @Autowired lateinit var memberRepository: MemberRepository

    // 요청을 원하는 시점에 멈춰 경합 순서를 재현하기 위해 spy 사용
    @MockitoSpyBean lateinit var meetingRepository: MeetingRepository

    init {
        afterTest {
            reset(meetingRepository)
            noticeReadRepository.deleteAll()
            noticeRepository.deleteAll()
            memberRepository.deleteAll()
            meetingRepository.deleteAll()
        }

        Given("관리자 2명이 있는 모임에 공지 2개가 있을 때") {
            When("두 관리자가 거의 동시에 서로 다른 공지를 고정하면") {
                Then("뒤 요청은 앞 요청이 끝날 때까지 기다린 뒤 처리되어 뒤 요청의 공지 1개만 고정된다") {
                    val meetingId = checkNotNull(meetingRepository.save(Meeting(name = "모아모아", inviteCode = "PINLOCK1")).id)
                    memberRepository.save(Member(meetingId = meetingId, userId = ADMIN_USER_ID, role = MemberRole.ADMIN))
                    memberRepository.save(Member(meetingId = meetingId, userId = SUB_ADMIN_USER_ID, role = MemberRole.ADMIN))
                    val first = createdNotice(meetingId)
                    val second = createdNotice(meetingId)
                    // 앞 요청이 모임을 잠근 직후 멈춤
                    val pause = Pause()
                    doAnswer(afterReal(meetingRepository, pause::hold)).`when`(meetingRepository).findByIdForUpdate(anyLong())
                    val executor = Executors.newFixedThreadPool(2)

                    try {
                        val pinFirst = executor.start { noticeService.pinNotice(meetingId, first, ADMIN_USER_ID) }
                        pause.awaitPaused()
                        val pinSecond = executor.start { noticeService.pinNotice(meetingId, second, SUB_ADMIN_USER_ID) }

                        shouldThrow<TimeoutException> { pinSecond.get(WAIT_MILLIS, TimeUnit.MILLISECONDS) }
                        pause.release()

                        pinFirst.get(10, TimeUnit.SECONDS).shouldBeNull()
                        pinSecond.get(10, TimeUnit.SECONDS).shouldBeNull()
                    } finally {
                        pause.release()
                        executor.shutdownNow()
                    }
                    noticeRepository.findById(first).orElseThrow().pinnedAt.shouldBeNull()
                    noticeRepository.findById(second).orElseThrow().pinnedAt.shouldNotBeNull()
                    noticeRepository.findAllByMeetingIdAndPinnedAtIsNotNull(meetingId).size shouldBe 1
                }
            }
        }
    }

    private fun createdNotice(meetingId: Long): Long =
        noticeService.createNotice(meetingId, ADMIN_USER_ID, NoticeCreateRequest(title = "공지", content = "내용")).noticeId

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
        private const val ADMIN_USER_ID = 9821L
        private const val SUB_ADMIN_USER_ID = 9822L

        // 다른 요청을 기다리는 시간 (H2 잠금 대기 2초보다 짧게)
        private const val WAIT_MILLIS = 500L
    }
}
