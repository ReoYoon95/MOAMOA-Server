package com.teamani.moamoa.notice

import com.teamani.moamoa.global.exception.ApiException
import com.teamani.moamoa.global.exception.ErrorCode
import com.teamani.moamoa.meeting.entity.Meeting
import com.teamani.moamoa.meeting.repository.MeetingRepository
import com.teamani.moamoa.member.entity.Member
import com.teamani.moamoa.member.entity.MemberRole
import com.teamani.moamoa.member.repository.MemberRepository
import com.teamani.moamoa.notice.dto.NoticeCreateRequest
import com.teamani.moamoa.notice.dto.NoticeUpdateRequest
import com.teamani.moamoa.notice.repository.NoticeReadRepository
import com.teamani.moamoa.notice.repository.NoticeRepository
import com.teamani.moamoa.notice.service.NoticeService
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import java.util.Optional

// 실제 트랜잭션·DB에서 공지 고정(15-1)·해제(15-2)의 모임당 1개 유지, 반복 요청, 권한, 수정·[취소] 표시·삭제와의 관계를 확인
@SpringBootTest
@ActiveProfiles("test")
class NoticePinIntegrationTests : BehaviorSpec() {

    override fun extensions() = listOf(SpringExtension)

    @Autowired lateinit var noticeService: NoticeService
    @Autowired lateinit var noticeRepository: NoticeRepository
    @Autowired lateinit var noticeReadRepository: NoticeReadRepository
    @Autowired lateinit var meetingRepository: MeetingRepository
    @Autowired lateinit var memberRepository: MemberRepository

    private var sequence = 0

    init {
        // 다른 테스트가 공지·구성원·모임 수를 확인하므로 테스트마다 만든 데이터를 정리
        afterTest {
            noticeReadRepository.deleteAll()
            noticeRepository.deleteAll()
            memberRepository.deleteAll()
            meetingRepository.deleteAll()
        }

        Given("관리자 2명과 구성원 1명이 있는 모임에 공지 2개가 있을 때") {
            When("관리자가 공지를 고정하면") {
                Then("200과 isPinned true를 반환하고 그 공지만 고정된다") {
                    val group = savedGroup()
                    val first = createdNotice(group)
                    val second = createdNotice(group)

                    val response = noticeService.pinNotice(group.meetingId, first, ADMIN_USER_ID)

                    response.noticeId shouldBe first
                    response.isPinned shouldBe true
                    pinnedAt(first).shouldNotBeNull()
                    pinnedAt(second).shouldBeNull()
                }
            }

            When("다른 관리자가 다른 공지를 고정하면") {
                Then("기존 고정은 해제되고 새 공지만 고정된다") {
                    val group = savedGroup()
                    val first = createdNotice(group)
                    val second = createdNotice(group)
                    noticeService.pinNotice(group.meetingId, first, ADMIN_USER_ID)

                    noticeService.pinNotice(group.meetingId, second, SUB_ADMIN_USER_ID)

                    pinnedAt(first).shouldBeNull()
                    pinnedAt(second).shouldNotBeNull()
                }
            }

            When("이미 고정된 공지를 다시 고정하면") {
                Then("200이고 고정 일시는 처음 그대로다") {
                    val group = savedGroup()
                    val first = createdNotice(group)
                    noticeService.pinNotice(group.meetingId, first, ADMIN_USER_ID)
                    val pinnedAt = pinnedAt(first)

                    noticeService.pinNotice(group.meetingId, first, ADMIN_USER_ID).isPinned shouldBe true

                    pinnedAt(first) shouldBe pinnedAt
                }
            }

            When("고정된 공지를 해제하면") {
                Then("200과 isPinned false를 반환하고 고정이 풀린다") {
                    val group = savedGroup()
                    val first = createdNotice(group)
                    noticeService.pinNotice(group.meetingId, first, ADMIN_USER_ID)

                    val response = noticeService.unpinNotice(group.meetingId, first, SUB_ADMIN_USER_ID)

                    response.isPinned shouldBe false
                    pinnedAt(first).shouldBeNull()
                }
            }

            When("고정되지 않은 공지를 해제하면") {
                Then("200이고 다른 고정 공지는 그대로다") {
                    val group = savedGroup()
                    val first = createdNotice(group)
                    val second = createdNotice(group)
                    noticeService.pinNotice(group.meetingId, first, ADMIN_USER_ID)

                    noticeService.unpinNotice(group.meetingId, second, ADMIN_USER_ID).isPinned shouldBe false

                    pinnedAt(first).shouldNotBeNull()
                }
            }

            When("일반 구성원이 고정·해제를 요청하면") {
                Then("403이고 고정 상태는 바뀌지 않는다") {
                    val group = savedGroup()
                    val first = createdNotice(group)
                    val second = createdNotice(group)
                    noticeService.pinNotice(group.meetingId, first, ADMIN_USER_ID)

                    shouldThrow<ApiException> {
                        noticeService.pinNotice(group.meetingId, second, MEMBER_USER_ID)
                    }.errorCode shouldBe ErrorCode.FORBIDDEN
                    shouldThrow<ApiException> {
                        noticeService.unpinNotice(group.meetingId, first, MEMBER_USER_ID)
                    }.errorCode shouldBe ErrorCode.FORBIDDEN

                    pinnedAt(first).shouldNotBeNull()
                    pinnedAt(second).shouldBeNull()
                }
            }

            When("고정된 공지를 수정하거나 정산 취소로 [취소] 표시가 붙으면") {
                Then("고정이 유지된다") {
                    val group = savedGroup()
                    val first = createdNotice(group)
                    noticeService.pinNotice(group.meetingId, first, ADMIN_USER_ID)

                    noticeService.updateNotice(group.meetingId, first, ADMIN_USER_ID, NoticeUpdateRequest(title = Optional.of("바뀐 제목")))
                    noticeService.markCanceled(group.meetingId, first, "이 정산은 취소되었습니다.")

                    pinnedAt(first).shouldNotBeNull()
                }
            }

            When("고정된 정산 안내 공지가 정산 수정으로 [변경] 표시되고 새 안내 공지가 올라가면") {
                Then("기존 공지는 고정이 유지되고 새 공지는 자동으로 고정되지 않는다") {
                    val group = savedGroup()
                    val first = createdNotice(group)
                    noticeService.pinNotice(group.meetingId, first, ADMIN_USER_ID)

                    noticeService.markChanged(group.meetingId, first)
                    val adminMemberId = checkNotNull(memberRepository.findByMeetingIdAndUserId(group.meetingId, ADMIN_USER_ID)?.id)
                    val newNotice = noticeService.createNoticeByMember(
                        group.meetingId,
                        adminMemberId,
                        NoticeCreateRequest(title = "새 정산 안내", content = "내용")
                    ).noticeId

                    pinnedAt(first).shouldNotBeNull()
                    pinnedAt(newNotice).shouldBeNull()
                    pinnedNoticeIds(group.meetingId) shouldContainExactly listOf(first)
                }
            }

            When("고정된 공지를 삭제하면") {
                Then("삭제되고 모임에 고정 공지가 남지 않는다") {
                    val group = savedGroup()
                    val first = createdNotice(group)
                    noticeService.pinNotice(group.meetingId, first, ADMIN_USER_ID)

                    noticeService.deleteNotice(group.meetingId, first, ADMIN_USER_ID)

                    pinnedNoticeIds(group.meetingId) shouldBe emptyList()
                }
            }
        }

        Given("공지 5개 중 가운데 공지가 고정된 모임에서 페이지 크기 2로 목록을 조회할 때") {
            When("첫 페이지부터 마지막 페이지까지 조회하면") {
                Then("고정 공지가 첫 페이지 맨 위에 한 번만 나오고(페이지 크기에 포함) 나머지는 최신순이다") {
                    val group = savedGroup()
                    val notices = (1..5).map { createdNotice(group) }
                    noticeService.pinNotice(group.meetingId, notices[2], ADMIN_USER_ID)

                    val pages = (0..2).map { noticeService.getNotices(group.meetingId, it, 2, MEMBER_USER_ID) }

                    pages.map { page -> page.notices.map { it.noticeId } } shouldContainExactly listOf(
                        listOf(notices[2], notices[4]),
                        listOf(notices[3], notices[1]),
                        listOf(notices[0])
                    )
                    pages[0].notices.map { it.isPinned } shouldContainExactly listOf(true, false)
                    pages.flatMap { it.notices }.count { it.isPinned } shouldBe 1
                    pages.map { it.hasNext } shouldContainExactly listOf(true, true, false)
                }
            }

            When("고정을 해제하고 다시 조회하면") {
                Then("모든 공지가 최신순으로 돌아가고 isPinned는 모두 false다") {
                    val group = savedGroup()
                    val notices = (1..3).map { createdNotice(group) }
                    noticeService.pinNotice(group.meetingId, notices[0], ADMIN_USER_ID)
                    noticeService.unpinNotice(group.meetingId, notices[0], ADMIN_USER_ID)

                    val page = noticeService.getNotices(group.meetingId, 0, 20, MEMBER_USER_ID)

                    page.notices.map { it.noticeId } shouldContainExactly notices.reversed()
                    page.notices.none { it.isPinned } shouldBe true
                }
            }

            When("구성원이 공지 상세를 조회하면") {
                Then("고정 공지는 isPinned true, 나머지는 false다") {
                    val group = savedGroup()
                    val pinned = createdNotice(group)
                    val normal = createdNotice(group)
                    noticeService.pinNotice(group.meetingId, pinned, ADMIN_USER_ID)

                    noticeService.getNoticeDetail(group.meetingId, pinned, MEMBER_USER_ID).isPinned shouldBe true
                    noticeService.getNoticeDetail(group.meetingId, normal, MEMBER_USER_ID).isPinned shouldBe false
                }
            }
        }

        Given("고정 공지가 있는 모임이 두 개일 때") {
            When("한 모임에서 다른 공지를 고정하면") {
                Then("다른 모임의 고정 공지는 그대로다") {
                    val group = savedGroup()
                    val other = savedGroup()
                    val otherPinned = createdNotice(other)
                    noticeService.pinNotice(other.meetingId, otherPinned, ADMIN_USER_ID)

                    noticeService.pinNotice(group.meetingId, createdNotice(group), ADMIN_USER_ID)

                    pinnedAt(otherPinned).shouldNotBeNull()
                }
            }

            When("다른 모임의 공지를 고정·해제하려 하면") {
                Then("404다") {
                    val group = savedGroup()
                    val other = savedGroup()
                    val otherNotice = createdNotice(other)

                    shouldThrow<ApiException> {
                        noticeService.pinNotice(group.meetingId, otherNotice, ADMIN_USER_ID)
                    }.errorCode shouldBe ErrorCode.NOT_FOUND
                    shouldThrow<ApiException> {
                        noticeService.unpinNotice(group.meetingId, otherNotice, ADMIN_USER_ID)
                    }.errorCode shouldBe ErrorCode.NOT_FOUND
                    pinnedAt(otherNotice).shouldBeNull()
                }
            }
        }

        Given("삭제된 모임이거나 없는 공지일 때") {
            When("고정을 요청하면") {
                Then("404다") {
                    val group = savedGroup()
                    val first = createdNotice(group)

                    shouldThrow<ApiException> {
                        noticeService.pinNotice(group.meetingId, NO_NOTICE_ID, ADMIN_USER_ID)
                    }.errorCode shouldBe ErrorCode.NOT_FOUND

                    meetingRepository.findById(group.meetingId).orElseThrow().also { it.end() }.let { meetingRepository.save(it) }
                    shouldThrow<ApiException> {
                        noticeService.pinNotice(group.meetingId, first, ADMIN_USER_ID)
                    }.errorCode shouldBe ErrorCode.NOT_FOUND
                    pinnedAt(first).shouldBeNull()
                }
            }
        }
    }

    private data class Group(val meetingId: Long)

    // 관리자(ADMIN_USER_ID)·부관리자(SUB_ADMIN_USER_ID)·구성원(MEMBER_USER_ID)이 있는 모임 저장
    private fun savedGroup(): Group {
        sequence++
        val meetingId = checkNotNull(meetingRepository.save(Meeting(name = "고정$sequence", inviteCode = "PIN%05d".format(sequence))).id)
        memberRepository.save(Member(meetingId = meetingId, userId = ADMIN_USER_ID, role = MemberRole.ADMIN))
        memberRepository.save(Member(meetingId = meetingId, userId = SUB_ADMIN_USER_ID, role = MemberRole.ADMIN))
        memberRepository.save(Member(meetingId = meetingId, userId = MEMBER_USER_ID, role = MemberRole.MEMBER))
        return Group(meetingId)
    }

    private fun createdNotice(group: Group): Long =
        noticeService.createNotice(group.meetingId, ADMIN_USER_ID, NoticeCreateRequest(title = "공지", content = "내용")).noticeId

    private fun pinnedAt(noticeId: Long) = noticeRepository.findById(noticeId).orElseThrow().pinnedAt

    private fun pinnedNoticeIds(meetingId: Long) =
        noticeRepository.findAll().filter { it.meetingId == meetingId && it.pinnedAt != null }.map { it.id }

    companion object {
        private const val ADMIN_USER_ID = 9811L
        private const val SUB_ADMIN_USER_ID = 9812L
        private const val MEMBER_USER_ID = 9813L
        private const val NO_NOTICE_ID = 999_999L
    }
}
