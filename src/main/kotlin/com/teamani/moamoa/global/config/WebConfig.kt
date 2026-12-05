package com.teamani.moamoa.global.config

import com.teamani.moamoa.global.auth.CurrentUserId
import com.teamani.moamoa.global.auth.CurrentUserIdArgumentResolver
import com.teamani.moamoa.global.auth.JwtTokenProvider
import com.teamani.moamoa.global.qa.QaCurrentUserIdArgumentResolver
import com.teamani.moamoa.user.repository.AppUserRepository
import org.springdoc.core.utils.SpringDocUtils
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Lazy
import org.springframework.web.method.support.HandlerMethodArgumentResolver
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

// @WebMvcTest는 WebMvcConfigurer를 불러오지만 JwtTokenProvider·AppUserRepository는 불러오지 않으므로,
// @CurrentUserId를 쓰지 않는 Controller 테스트가 이 Bean 없이도 실행되도록 @Lazy로 주입
@Configuration
class WebConfig(
    @Lazy private val jwtTokenProvider: JwtTokenProvider,
    @Lazy private val appUserRepository: AppUserRepository,
    @Value("\${moamoa.qa-mode.enabled:false}") qaModeValue: String
) : WebMvcConfigurer {

    // QaUserInitializer의 @ConditionalOnProperty(havingValue = "true")와 같은 기준으로 판단 (yes·on·1은 꺼진 것으로 처리)
    private val qaModeEnabled = qaModeValue.equals("true", ignoreCase = true)

    // @CurrentUserId 값은 토큰에서 꺼내 채우므로, Swagger 문서에 요청 파라미터로 나오지 않게 제외
    init {
        SpringDocUtils.getConfig().addAnnotationsToIgnore(CurrentUserId::class.java)
    }

    // QA 모드면 Authorization 헤더가 없는 요청만 X-QA-User 헤더로 요청자를 정하는 Resolver 등록 (기본은 액세스 토큰 Resolver)
    override fun addArgumentResolvers(resolvers: MutableList<HandlerMethodArgumentResolver>) {
        val tokenResolver = CurrentUserIdArgumentResolver(jwtTokenProvider)
        val resolver = if (qaModeEnabled) {
            QaCurrentUserIdArgumentResolver(tokenResolver, appUserRepository)
        } else {
            tokenResolver
        }
        resolvers.add(resolver)
    }
}
