package com.teamani.moamoa.member.controller

import com.teamani.moamoa.global.auth.JwtTokenProvider
import com.teamani.moamoa.global.exception.ApiException
import com.teamani.moamoa.global.exception.ErrorCode
import com.teamani.moamoa.member.dto.MemberLeaveResponse
import com.teamani.moamoa.member.dto.MemberListResponse
import com.teamani.moamoa.member.dto.MemberRoleUpdateRequest
import com.teamani.moamoa.member.dto.MemberRoleUpdateResponse
import com.teamani.moamoa.member.dto.MemberSummaryResponse
import com.teamani.moamoa.member.entity.MemberRole
import com.teamani.moamoa.member.service.MemberService
import com.teamani.moamoa.user.entity.ProfileColor
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch

@WebMvcTest(controllers = [MemberController::class])
class MemberControllerTests : BehaviorSpec() {

    override fun extensions() = listOf(SpringExtension)

    @Autowired
    lateinit var mockMvc: MockMvc

    @MockitoBean
    lateinit var memberService: MemberService

    @MockitoBean
    lateinit var jwtTokenProvider: JwtTokenProvider

    init {
        beforeTest {
            `when`(jwtTokenProvider.getUserId(ACCESS_TOKEN)).thenReturn(USER_ID)
        }

        Given("구성원 목록 조회 요청(GET /v1/meetings/{meetingId}/members)이 주어졌을 때") {
            When("모임 구성원이 요청하면") {
                Then("200과 구성원 목록을 이름·프로필 색과 함께 반환한다") {
                    `when`(memberService.getMembers(1L, USER_ID)).thenReturn(
                        MemberListResponse(
                            listOf(
                                MemberSummaryResponse(100L, "김모아", ProfileColor.LIGHT_BLUE, MemberRole.ADMIN),
                                MemberSummaryResponse(200L, "이모아", ProfileColor.BLUE, MemberRole.MEMBER),
                            )
                        )
                    )

                    mockMvc.get("/v1/meetings/1/members") {
                        header(HttpHeaders.AUTHORIZATION, BEARER_TOKEN)
                    }.andExpect {
                        status { isOk() }
                        jsonPath("$.success") { value(true) }
                        jsonPath("$.data.members[0].memberId") { value(100) }
                        jsonPath("$.data.members[0].userName") { value("김모아") }
                        jsonPath("$.data.members[0].profileColor") { value("LIGHT_BLUE") }
                        jsonPath("$.data.members[1].profileColor") { value("BLUE") }
                        jsonPath("$.data.members[0].role") { value("ADMIN") }
                        jsonPath("$.data.members[1].role") { value("MEMBER") }
                    }
                }
            }
        }

        Given("모임 탈퇴 요청(DELETE /v1/meetings/{meetingId}/members/me)이 주어졌을 때") {
            When("MEMBER가 요청하면") {
                Then("200과 meetingId를 반환한다") {
                    `when`(memberService.leaveMeeting(1L, USER_ID)).thenReturn(MemberLeaveResponse(1L))

                    mockMvc.delete("/v1/meetings/1/members/me") {
                        header(HttpHeaders.AUTHORIZATION, BEARER_TOKEN)
                    }.andExpect {
                        status { isOk() }
                        jsonPath("$.data.meetingId") { value(1) }
                    }
                }
            }
            When("OWNER가 요청하면") {
                Then("422 UNPROCESSABLE_ENTITY를 응답한다") {
                    `when`(memberService.leaveMeeting(2L, USER_ID))
                        .thenThrow(ApiException(ErrorCode.UNPROCESSABLE_ENTITY, "메인 관리자는 메인 관리자를 넘긴 뒤 모임을 나갈 수 있습니다."))

                    mockMvc.delete("/v1/meetings/2/members/me") {
                        header(HttpHeaders.AUTHORIZATION, BEARER_TOKEN)
                    }.andExpect {
                        status { isEqualTo(422) }
                        jsonPath("$.success") { value(false) }
                        jsonPath("$.error.code") { value("UNPROCESSABLE_ENTITY") }
                    }
                }
            }
        }

        Given("구성원 역할 변경 요청(PATCH /v1/meetings/{meetingId}/members/{memberId}/role)이 주어졌을 때") {
            When("메인 관리자가 허용된 역할로 요청하면") {
                Then("200과 대상 역할·바뀐 내 역할을 반환한다") {
                    `when`(memberService.changeRole(1L, 5L, USER_ID, MemberRoleUpdateRequest(role = "OWNER")))
                        .thenReturn(MemberRoleUpdateResponse(memberId = 5L, role = MemberRole.OWNER, myRole = MemberRole.ADMIN))

                    mockMvc.patch("/v1/meetings/1/members/5/role") {
                        header(HttpHeaders.AUTHORIZATION, BEARER_TOKEN)
                        contentType = MediaType.APPLICATION_JSON
                        content = """{"role":"OWNER"}"""
                    }.andExpect {
                        status { isOk() }
                        jsonPath("$.data.memberId") { value(5) }
                        jsonPath("$.data.role") { value("OWNER") }
                        jsonPath("$.data.myRole") { value("ADMIN") }
                    }
                }
            }
            When("role이 허용되지 않는 값이면") {
                Then("400 VALIDATION_ERROR를 응답한다") {
                    mockMvc.patch("/v1/meetings/1/members/5/role") {
                        header(HttpHeaders.AUTHORIZATION, BEARER_TOKEN)
                        contentType = MediaType.APPLICATION_JSON
                        content = """{"role":"LEADER"}"""
                    }.andExpect {
                        status { isBadRequest() }
                        jsonPath("$.error.code") { value("VALIDATION_ERROR") }
                    }
                }
            }
            When("role이 없으면") {
                Then("400 VALIDATION_ERROR를 응답한다") {
                    mockMvc.patch("/v1/meetings/1/members/5/role") {
                        header(HttpHeaders.AUTHORIZATION, BEARER_TOKEN)
                        contentType = MediaType.APPLICATION_JSON
                        content = """{}"""
                    }.andExpect {
                        status { isBadRequest() }
                        jsonPath("$.error.code") { value("VALIDATION_ERROR") }
                    }
                }
            }
        }
    }

    companion object {
        // 토큰 검증은 mock으로 대체: ACCESS_TOKEN을 보내면 USER_ID로 인증
        private const val USER_ID = 1L
        private const val ACCESS_TOKEN = "test-access-token"
        private const val BEARER_TOKEN = "Bearer $ACCESS_TOKEN"
    }
}
