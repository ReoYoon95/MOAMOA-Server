package com.teamani.moamoa.global.qa

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.nulls.shouldBeNull
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.ApplicationContext
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get

// QA 모드가 꺼진 기본 설정에서는 X-QA-User 헤더로 요청자를 지정할 수 없고 QA 사용자도 생성되지 않는지 검증
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class QaModeDisabledIntegrationTests : BehaviorSpec() {

    override fun extensions() = listOf(SpringExtension)

    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var applicationContext: ApplicationContext

    init {
        Given("QA 모드가 꺼진 기본 설정일 때") {
            When("액세스 토큰 없이 X-QA-User 헤더만 보내면") {
                Then("기존과 같이 401 UNAUTHORIZED를 응답한다") {
                    mockMvc.get("/v1/me") { header(QaUsers.HEADER, "1") }.andExpect {
                        status { isUnauthorized() }
                        jsonPath("$.error.code") { value("UNAUTHORIZED") }
                    }
                }
            }

            When("빈을 조회하면") {
                Then("QA 사용자 초기화기가 등록되지 않는다") {
                    applicationContext.getBeanProvider(QaUserInitializer::class.java).ifAvailable.shouldBeNull()
                }
            }
        }
    }
}
