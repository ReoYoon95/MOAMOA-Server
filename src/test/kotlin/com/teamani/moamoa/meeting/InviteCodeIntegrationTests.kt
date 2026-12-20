package com.teamani.moamoa.meeting

import com.jayway.jsonpath.JsonPath
import com.teamani.moamoa.global.auth.JwtTokenProvider
import com.teamani.moamoa.meeting.entity.Meeting
import com.teamani.moamoa.meeting.repository.MeetingRepository
import com.teamani.moamoa.member.entity.Member
import com.teamani.moamoa.member.entity.MemberRole
import com.teamani.moamoa.member.repository.MemberRepository
import com.teamani.moamoa.user.entity.AppUser
import com.teamani.moamoa.user.repository.AppUserRepository
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldMatch
import org.hamcrest.Matchers.containsString
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.reset
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.OffsetDateTime

// 초대코드 재발급(13-1)·비활성화(13-2)와 바뀐 가입(1-3)·초대코드 조회(1-9)를 실제 트랜잭션·DB 제약을 거친 HTTP 응답으로 검증
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class InviteCodeIntegrationTests : BehaviorSpec() {

    override fun extensions() = listOf(SpringExtension)

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var jwtTokenProvider: JwtTokenProvider
    @Autowired lateinit var jdbcTemplate: JdbcTemplate
    @Autowired lateinit var memberRepository: MemberRepository
    @Autowired lateinit var appUserRepository: AppUserRepository

    // 초대코드 중복 확인 직후 다른 요청이 같은 코드를 저장하는 상황 재현에 사용
    @MockitoSpyBean lateinit var meetingRepository: MeetingRepository

    // 초대코드로 가입하는 사용자 (가입은 사용 중인 계정만 가능)
    private var joinerUserId = 0L

    init {
        beforeEach {
            joinerUserId = checkNotNull(
                appUserRepository.save(
                    AppUser(name = "김모아", email = "invite-joiner@moamoa.test", password = "encoded", termsAgreedAt = OffsetDateTime.now())
                ).id
            )
        }

        afterTest {
            reset(meetingRepository)
            memberRepository.deleteAll()
            meetingRepository.deleteAll()
        }

        afterEach {
            appUserRepository.deleteById(joinerUserId)
        }

        Given("메인 관리자·부관리자·일반 구성원이 있는 모임에서") {
            When("메인 관리자가 초대코드를 재발급하면") {
                Then("200과 이전과 다른 영문 대문자·숫자 8자 코드를 반환하고, 초대코드 조회도 새 코드다") {
                    val meetingId = savedMeeting("OLD00001")

                    val newCode = reissue(meetingId, OWNER_USER_ID).andExpect {
                        status { isOk() }
                        jsonPath("$.success") { value(true) }
                    }.inviteCode()

                    newCode shouldMatch Regex("[A-Z0-9]{8}")
                    newCode shouldNotBe "OLD00001"
                    meetingRepository.findById(meetingId).orElseThrow().inviteCode shouldBe newCode
                    mockMvc.get("/v1/meetings/$meetingId/invite-code") {
                        header(HttpHeaders.AUTHORIZATION, bearer(OWNER_USER_ID))
                    }.andExpect {
                        status { isOk() }
                        jsonPath("$.data.inviteCode") { value(newCode) }
                    }
                }
            }

            When("부관리자가 초대코드를 재발급하면") {
                Then("200과 새 코드를 반환한다") {
                    val meetingId = savedMeeting("OLD00002")

                    val newCode = reissue(meetingId, ADMIN_USER_ID).andExpect { status { isOk() } }.inviteCode()

                    meetingRepository.findById(meetingId).orElseThrow().inviteCode shouldBe newCode
                }
            }

            When("재발급한 뒤 이전 코드와 새 코드로 가입하면") {
                Then("이전 코드는 404 NOT_FOUND이고 새 코드로는 가입된다") {
                    val meetingId = savedMeeting("OLD00003")
                    val newCode = reissue(meetingId, OWNER_USER_ID).inviteCode()

                    join("OLD00003").andExpect {
                        status { isNotFound() }
                        jsonPath("$.error.code") { value("NOT_FOUND") }
                    }
                    join(newCode).andExpect {
                        status { isCreated() }
                        jsonPath("$.data.meetingId") { value(meetingId.toInt()) }
                    }
                }
            }

            When("관리자가 초대코드를 비활성화하면") {
                Then("200과 inviteCode null을 반환하고, 초대코드 조회도 null이며 이전 코드로는 가입할 수 없다") {
                    val meetingId = savedMeeting("OLD00004")

                    disable(meetingId, ADMIN_USER_ID).andExpect {
                        status { isOk() }
                        content { string(containsString(INVITE_CODE_NULL)) }
                    }

                    meetingRepository.findById(meetingId).orElseThrow().inviteCode.shouldBeNull()
                    mockMvc.get("/v1/meetings/$meetingId/invite-code") {
                        header(HttpHeaders.AUTHORIZATION, bearer(OWNER_USER_ID))
                    }.andExpect {
                        status { isOk() }
                        content { string(containsString(INVITE_CODE_NULL)) }
                    }
                    join("OLD00004").andExpect {
                        status { isNotFound() }
                        jsonPath("$.error.code") { value("NOT_FOUND") }
                    }
                }
            }

            When("이미 비활성화된 초대코드를 다시 비활성화하면") {
                Then("두 번 모두 200이다") {
                    val meetingId = savedMeeting("OLD00005")

                    disable(meetingId, OWNER_USER_ID).andExpect { status { isOk() } }
                    disable(meetingId, OWNER_USER_ID).andExpect {
                        status { isOk() }
                        content { string(containsString(INVITE_CODE_NULL)) }
                    }
                }
            }

            When("비활성화한 뒤 재발급하면") {
                Then("새 코드로 다시 가입할 수 있다") {
                    val meetingId = savedMeeting("OLD00006")
                    disable(meetingId, OWNER_USER_ID)

                    val newCode = reissue(meetingId, OWNER_USER_ID).andExpect { status { isOk() } }.inviteCode()

                    newCode shouldNotBe "OLD00006"
                    join(newCode).andExpect { status { isCreated() } }
                }
            }

            When("재발급·비활성화를 해도") {
                Then("이미 가입한 구성원은 그대로다") {
                    val meetingId = savedMeeting("OLD00007")

                    reissue(meetingId, OWNER_USER_ID)
                    disable(meetingId, OWNER_USER_ID)

                    memberRepository.countByMeetingId(meetingId) shouldBe 3L
                }
            }

            When("일반 구성원이나 구성원이 아닌 사용자가 재발급·비활성화를 요청하면") {
                Then("403 FORBIDDEN이고 초대코드는 그대로다") {
                    val meetingId = savedMeeting("OLD00008")

                    listOf(MEMBER_USER_ID, OUTSIDER_USER_ID).forEach { userId ->
                        reissue(meetingId, userId).andExpect {
                            status { isForbidden() }
                            jsonPath("$.error.code") { value("FORBIDDEN") }
                        }
                        disable(meetingId, userId).andExpect {
                            status { isForbidden() }
                            jsonPath("$.error.code") { value("FORBIDDEN") }
                        }
                    }

                    meetingRepository.findById(meetingId).orElseThrow().inviteCode shouldBe "OLD00008"
                }
            }
        }

        Given("삭제된 모임이나 없는 모임에") {
            When("재발급·비활성화를 요청하면") {
                Then("404 NOT_FOUND다") {
                    val meetingId = savedMeeting("OLD00009")
                    jdbcTemplate.update("update meeting set ended_at = ? where id = ?", OffsetDateTime.now(), meetingId)

                    listOf(meetingId, NOT_EXIST_MEETING_ID).forEach { id ->
                        reissue(id, OWNER_USER_ID).andExpect {
                            status { isNotFound() }
                            jsonPath("$.error.code") { value("NOT_FOUND") }
                        }
                        disable(id, OWNER_USER_ID).andExpect {
                            status { isNotFound() }
                            jsonPath("$.error.code") { value("NOT_FOUND") }
                        }
                    }
                }
            }
        }

        Given("두 모임에서") {
            When("모두 초대코드를 비활성화하면") {
                Then("UNIQUE 제약이 있어도 둘 다 200이다 (NULL끼리는 중복이 아님)") {
                    val first = savedMeeting("OLD00010")
                    val second = savedMeeting("OLD00011")

                    disable(first, OWNER_USER_ID).andExpect { status { isOk() } }
                    disable(second, OWNER_USER_ID).andExpect { status { isOk() } }

                    meetingRepository.findById(first).orElseThrow().inviteCode.shouldBeNull()
                    meetingRepository.findById(second).orElseThrow().inviteCode.shouldBeNull()
                }
            }
        }

        Given("중복 확인을 통과한 직후 다른 모임이 같은 초대코드를 먼저 저장했을 때") {
            When("재발급하면") {
                Then("409 CONFLICT이고 기존 초대코드는 그대로다") {
                    val meetingId = savedMeeting("OLD00012")
                    doAnswer { invocation ->
                        jdbcTemplate.update(
                            "insert into meeting (name, invite_code, created_at) values (?, ?, ?)",
                            "다른 모임", invocation.getArgument<String>(0), OffsetDateTime.now()
                        )
                        false
                    }.`when`(meetingRepository).existsByInviteCode(anyString())

                    reissue(meetingId, OWNER_USER_ID).andExpect {
                        status { isConflict() }
                        jsonPath("$.error.code") { value("CONFLICT") }
                    }

                    meetingRepository.findById(meetingId).orElseThrow().inviteCode shouldBe "OLD00012"
                }
            }
        }
    }

    // 메인 관리자·부관리자·일반 구성원이 있는 모임 저장
    private fun savedMeeting(inviteCode: String): Long {
        val meetingId = checkNotNull(meetingRepository.save(Meeting(name = "모아모아", inviteCode = inviteCode)).id)
        memberRepository.save(Member(meetingId = meetingId, userId = OWNER_USER_ID, role = MemberRole.OWNER))
        memberRepository.save(Member(meetingId = meetingId, userId = ADMIN_USER_ID, role = MemberRole.ADMIN))
        memberRepository.save(Member(meetingId = meetingId, userId = MEMBER_USER_ID, role = MemberRole.MEMBER))
        return meetingId
    }

    private fun reissue(meetingId: Long, userId: Long): ResultActionsDsl =
        mockMvc.post("/v1/meetings/$meetingId/invite-code") { header(HttpHeaders.AUTHORIZATION, bearer(userId)) }

    private fun disable(meetingId: Long, userId: Long): ResultActionsDsl =
        mockMvc.delete("/v1/meetings/$meetingId/invite-code") { header(HttpHeaders.AUTHORIZATION, bearer(userId)) }

    private fun join(inviteCode: String): ResultActionsDsl =
        mockMvc.post("/v1/me/meetings") {
            header(HttpHeaders.AUTHORIZATION, bearer(joinerUserId))
            contentType = MediaType.APPLICATION_JSON
            content = """{"inviteCode":"$inviteCode"}"""
        }

    private fun ResultActionsDsl.inviteCode(): String =
        JsonPath.read(andReturn().response.contentAsString, "$.data.inviteCode")

    private fun bearer(userId: Long) = "Bearer ${jwtTokenProvider.createAccessToken(userId)}"

    companion object {
        private const val OWNER_USER_ID = 9831L
        private const val ADMIN_USER_ID = 9832L
        private const val MEMBER_USER_ID = 9833L
        private const val OUTSIDER_USER_ID = 9834L
        private const val NOT_EXIST_MEETING_ID = 999_999L

        // inviteCode가 빠지지 않고 null로 응답되는지 확인
        private const val INVITE_CODE_NULL = "\"inviteCode\":null"
    }
}
