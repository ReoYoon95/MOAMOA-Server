package com.teamani.moamoa.global.qa

import com.teamani.moamoa.user.entity.AppUser
import com.teamani.moamoa.user.repository.AppUserRepository
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Component
import java.time.OffsetDateTime
import java.util.UUID

// QA 모드일 때 서버 시작 시 없는 QA 사용자만 생성 (이미 있으면 건너뜀)
// 비밀번호는 무작위 값이라 QA 사용자 계정으로 로그인 불가
@Component
@ConditionalOnProperty(name = ["moamoa.qa-mode.enabled"], havingValue = "true")
class QaUserInitializer(
    private val appUserRepository: AppUserRepository,
    private val passwordEncoder: PasswordEncoder
) : ApplicationRunner {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun run(args: ApplicationArguments) {
        log.warn(
            "QA 모드 활성화: Authorization 헤더 없이 모든 API 호출 가능, {} 헤더(1~{})로 요청자 지정",
            QaUsers.HEADER, QaUsers.COUNT
        )

        val now = OffsetDateTime.now()
        QaUsers.NUMBERS
            .filterNot { appUserRepository.existsByEmail(QaUsers.email(it)) }
            .forEach { number ->
                appUserRepository.save(
                    AppUser(
                        name = QaUsers.name(number),
                        email = QaUsers.email(number),
                        password = checkNotNull(passwordEncoder.encode(UUID.randomUUID().toString())) {
                            "비밀번호 암호화에 실패했습니다."
                        },
                        termsAgreedAt = now,
                        createdAt = now
                    )
                )
                log.info("QA 사용자 생성 qaUser={}", number)
            }
    }
}
