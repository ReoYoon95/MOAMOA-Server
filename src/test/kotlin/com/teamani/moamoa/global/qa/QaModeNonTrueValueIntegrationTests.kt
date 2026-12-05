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

// QA 모드 설정값이 true가 아니면(yes 등) 요청자 Resolver와 QA 사용자 초기화기가 모두 꺼진 상태로 일치하는지 검증
// 다른 테스트 컨텍스트와 H2 메모리 DB를 공유하지 않도록 전용 DB 이름 사용
@SpringBootTest(
    properties = [
        "moamoa.qa-mode.enabled=yes",
        "spring.datasource.url=jdbc:h2:mem:moamoa_qa_non_true;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
    ]
)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class QaModeNonTrueValueIntegrationTests : BehaviorSpec() {

    override fun extensions() = listOf(SpringExtension)

    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var applicationContext: ApplicationContext

    init {
        Given("QA 모드 설정값이 yes일 때") {
            When("빈을 조회하면") {
                Then("QA 사용자 초기화기가 등록되지 않는다") {
                    applicationContext.getBeanProvider(QaUserInitializer::class.java).ifAvailable.shouldBeNull()
                }
            }

            When("액세스 토큰 없이 X-QA-User 헤더만 보내면") {
                Then("QA 모드가 꺼진 것으로 처리되어 401 UNAUTHORIZED를 응답한다") {
                    mockMvc.get("/v1/me") { header(QaUsers.HEADER, "1") }.andExpect {
                        status { isUnauthorized() }
                        jsonPath("$.error.code") { value("UNAUTHORIZED") }
                    }
                }
            }
        }
    }
}
