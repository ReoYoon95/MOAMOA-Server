package com.teamani.moamoa.global.qa

import com.jayway.jsonpath.JsonPath
import com.teamani.moamoa.meeting.repository.MeetingRepository
import com.teamani.moamoa.member.repository.MemberRepository
import com.teamani.moamoa.user.repository.AppUserRepository
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import java.util.UUID

// QA 모드에서 Authorization 헤더가 없으면 X-QA-User 헤더로, 있으면 토큰으로 요청자가 정해지는지 실제 HTTP 응답으로 검증
// 다른 테스트 컨텍스트와 H2 메모리 DB를 공유하지 않도록 QA 전용 DB 이름 사용
@SpringBootTest(
    properties = [
        "moamoa.qa-mode.enabled=true",
        "spring.datasource.url=jdbc:h2:mem:moamoa_qa;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
    ]
)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class QaModeIntegrationTests : BehaviorSpec() {

    override fun extensions() = listOf(SpringExtension)

    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var appUserRepository: AppUserRepository

    @Autowired
    lateinit var meetingRepository: MeetingRepository

    @Autowired
    lateinit var memberRepository: MemberRepository

    @Autowired
    lateinit var qaUserInitializer: QaUserInitializer

    init {
        // QA 사용자는 서버 시작 시 만들어지므로 테스트마다 모임·구성원만 정리
        afterTest {
            memberRepository.deleteAll()
            meetingRepository.deleteAll()
        }

        Given("QA 모드로 서버가 시작되었을 때") {
            When("QA 사용자를 조회하면") {
                Then("QA 사용자 1~3이 이름과 함께 생성되어 있다") {
                    QaUsers.NUMBERS.forEach { number ->
                        appUserRepository.findByEmail(QaUsers.email(number))?.name shouldBe QaUsers.name(number)
                    }
                }
            }

            When("QA 사용자 생성을 한 번 더 실행하면") {
                Then("이미 있는 사용자는 건너뛰어 QA 사용자는 3명만 존재한다") {
                    qaUserInitializer.run(DefaultApplicationArguments())

                    val qaEmails = QaUsers.NUMBERS.map { QaUsers.email(it) }.toSet()
                    appUserRepository.findAll().count { it.email in qaEmails } shouldBe QaUsers.COUNT
                }
            }
        }

        Given("액세스 토큰 없이 요청할 때") {
            When("X-QA-User 헤더 없이 내 정보를 조회하면") {
                Then("QA 사용자 1로 처리되어 200을 응답한다") {
                    mockMvc.get("/v1/me").andExpect {
                        status { isOk() }
                        jsonPath("$.data.email") { value(QaUsers.email(1)) }
                    }
                }
            }

            When("X-QA-User 헤더로 2를 보내면") {
                Then("QA 사용자 2로 처리되어 200을 응답한다") {
                    mockMvc.get("/v1/me") { header(QaUsers.HEADER, "2") }.andExpect {
                        status { isOk() }
                        jsonPath("$.data.email") { value(QaUsers.email(2)) }
                    }
                }
            }
        }

        Given("Authorization 헤더를 보낼 때") {
            When("회원가입으로 받은 실제 토큰과 X-QA-User 헤더를 함께 보내면") {
                Then("X-QA-User 헤더 대신 토큰의 사용자로 처리되어 200을 응답한다") {
                    val email = "real-${UUID.randomUUID()}@example.com"
                    val signUpBody = mockMvc.post("/v1/users") {
                        contentType = MediaType.APPLICATION_JSON
                        content = """{ "name": "실제 사용자", "email": "$email", "password": "password1", "agreedToTerms": true }"""
                    }.andExpect {
                        status { isCreated() }
                    }.andReturn().response.contentAsString
                    val accessToken = JsonPath.read<String>(signUpBody, "$.data.accessToken")

                    mockMvc.get("/v1/me") {
                        header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                        header(QaUsers.HEADER, "2")
                    }.andExpect {
                        status { isOk() }
                        jsonPath("$.data.email") { value(email) }
                    }
                }
            }

            listOf(
                "위조된 토큰" to "Bearer invalid-token",
                "빈 값" to "",
            ).forEach { (case, authorization) ->
                When("Authorization 헤더가 ${case}이면 X-QA-User 헤더가 있어도") {
                    Then("QA 모드가 아닐 때와 같이 401 UNAUTHORIZED를 응답한다") {
                        mockMvc.get("/v1/me") {
                            header(HttpHeaders.AUTHORIZATION, authorization)
                            header(QaUsers.HEADER, "3")
                        }.andExpect {
                            status { isUnauthorized() }
                            jsonPath("$.error.code") { value("UNAUTHORIZED") }
                        }
                    }
                }
            }
        }

        listOf(
            "숫자가 아닌 값" to "abc",
            "0" to "0",
            "범위를 넘는 값" to "4",
            "음수" to "-1",
            "소수" to "1.5",
            "빈 값" to "",
            "공백" to " ",
        ).forEach { (case, value) ->
            Given("X-QA-User 헤더가 $case(\"$value\")일 때") {
                When("내 정보를 조회하면") {
                    Then("400 INPUT_ERROR를 응답한다") {
                        mockMvc.get("/v1/me") { header(QaUsers.HEADER, value) }.andExpect {
                            status { isBadRequest() }
                            jsonPath("$.error.code") { value("INPUT_ERROR") }
                            jsonPath("$.error.message") { value("X-QA-User 헤더는 1~3 사이의 숫자여야 합니다.") }
                        }
                    }
                }
            }
        }

        Given("QA 사용자 1이 만든 모임에 QA 사용자 2가 초대코드로 가입했을 때") {
            When("각자 관리자 전용 API(모임 수정)를 호출하면") {
                Then("모임을 만든 QA 사용자 1은 200, 가입한 QA 사용자 2는 403 FORBIDDEN을 응답한다") {
                    val createResult = mockMvc.post("/v1/meetings") {
                        contentType = MediaType.APPLICATION_JSON
                        content = """{"name":"QA 모임"}"""
                    }.andExpect {
                        status { isCreated() }
                        jsonPath("$.data.myRole") { value("ADMIN") }
                    }.andReturn()
                    val meetingId = JsonPath.read<Number>(createResult.response.contentAsString, "$.data.meetingId").toLong()
                    val inviteCode = JsonPath.read<String>(createResult.response.contentAsString, "$.data.inviteCode")

                    mockMvc.post("/v1/me/meetings") {
                        header(QaUsers.HEADER, "2")
                        contentType = MediaType.APPLICATION_JSON
                        content = """{"inviteCode":"$inviteCode"}"""
                    }.andExpect {
                        status { isCreated() }
                        jsonPath("$.data.myRole") { value("MEMBER") }
                    }

                    mockMvc.patch("/v1/meetings/$meetingId") {
                        header(QaUsers.HEADER, "2")
                        contentType = MediaType.APPLICATION_JSON
                        content = """{"name":"이름 변경"}"""
                    }.andExpect {
                        status { isForbidden() }
                        jsonPath("$.error.code") { value("FORBIDDEN") }
                    }

                    mockMvc.patch("/v1/meetings/$meetingId") {
                        header(QaUsers.HEADER, "1")
                        contentType = MediaType.APPLICATION_JSON
                        content = """{"name":"이름 변경"}"""
                    }.andExpect {
                        status { isOk() }
                    }
                }
            }
        }

        Given("서버 실행 중 QA 사용자 3이 DB에서 없어졌을 때") {
            When("X-QA-User 헤더로 3을 보내면") {
                Then("500 INTERNAL_ERROR를 응답하고, QA 사용자 생성이 다시 실행되면 200을 응답한다") {
                    val qaUser = appUserRepository.findByEmail(QaUsers.email(3)).shouldNotBeNull()
                    appUserRepository.delete(qaUser)

                    mockMvc.get("/v1/me") { header(QaUsers.HEADER, "3") }.andExpect {
                        status { isInternalServerError() }
                        jsonPath("$.error.code") { value("INTERNAL_ERROR") }
                        jsonPath("$.error.message") { value("QA 사용자 3이 없습니다. 서버를 다시 시작해 주세요.") }
                    }

                    qaUserInitializer.run(DefaultApplicationArguments())

                    mockMvc.get("/v1/me") { header(QaUsers.HEADER, "3") }.andExpect {
                        status { isOk() }
                        jsonPath("$.data.email") { value(QaUsers.email(3)) }
                    }
                }
            }
        }
    }
}
