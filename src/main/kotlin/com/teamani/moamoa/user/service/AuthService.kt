package com.teamani.moamoa.user.service

import com.teamani.moamoa.global.exception.ApiException
import com.teamani.moamoa.global.exception.ErrorCode
import com.teamani.moamoa.user.dto.LoginRequest
import com.teamani.moamoa.user.dto.LogoutRequest
import com.teamani.moamoa.user.dto.TokenRefreshRequest
import com.teamani.moamoa.user.dto.TokenResponse
import com.teamani.moamoa.user.repository.AppUserRepository
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class AuthService(
    private val appUserRepository: AppUserRepository,
    private val passwordEncoder: PasswordEncoder,
    private val tokenService: TokenService
) {

    @Transactional
    fun login(request: LoginRequest, deviceId: UUID? = null): TokenResponse {
        val email = requireNotNull(request.email) { "이메일은 필수입니다." }.lowercase()
        val password = requireNotNull(request.password) { "비밀번호는 필수입니다." }

        // 무엇이 틀렸는지 구분하지 않도록 같은 응답 사용
        // 사용자를 잠금 조회한 뒤 비밀번호를 확인 (비밀번호 재설정이 진행 중이면 끝난 뒤의 비밀번호로 확인)
        val user = appUserRepository.findByEmailForUpdate(email)
            ?.takeIf { it.deletedAt == null && passwordEncoder.matches(password, it.password) }
            ?: throw ApiException(ErrorCode.UNAUTHORIZED, "이메일 또는 비밀번호가 올바르지 않습니다.")

        return toResponse(tokenService.issueTokens(checkNotNull(user.id) { "사용자 식별자가 없습니다." }, deviceId))
    }

    @Transactional
    fun refresh(request: TokenRefreshRequest, deviceId: UUID? = null): TokenResponse =
        toResponse(tokenService.reissueTokens(requireNotNull(request.refreshToken) { "리프레시 토큰은 필수입니다." }, deviceId))

    @Transactional
    fun logout(userId: Long, request: LogoutRequest) {
        tokenService.revokeToken(userId, requireNotNull(request.refreshToken) { "리프레시 토큰은 필수입니다." })
    }

    private fun toResponse(tokens: IssuedTokens) =
        TokenResponse(accessToken = tokens.accessToken, refreshToken = tokens.refreshToken)
}
