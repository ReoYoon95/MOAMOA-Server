package com.teamani.moamoa.user.service

import com.teamani.moamoa.global.auth.JwtTokenProvider
import com.teamani.moamoa.global.exception.ApiException
import com.teamani.moamoa.global.exception.ErrorCode
import com.teamani.moamoa.user.entity.AppUser
import com.teamani.moamoa.user.entity.RefreshToken
import com.teamani.moamoa.user.repository.AppUserRepository
import com.teamani.moamoa.user.repository.RefreshTokenRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.`when`
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.reset
import org.mockito.Mockito.verify
import java.time.Duration
import java.time.OffsetDateTime
import java.util.UUID

class TokenServiceTests : BehaviorSpec({

    val jwtTokenProvider: JwtTokenProvider = mock(JwtTokenProvider::class.java)
    val refreshTokenRepository: RefreshTokenRepository = mock(RefreshTokenRepository::class.java)
    val appUserRepository: AppUserRepository = mock(AppUserRepository::class.java)
    val tokenService = TokenService(jwtTokenProvider, refreshTokenRepository, appUserRepository)

    val userId = 7L

    fun token(id: Long, expiresAt: OffsetDateTime = OffsetDateTime.now().plusDays(1), deviceId: UUID? = null) =
        RefreshToken(id = id, userId = userId, tokenHash = "hash-$id", deviceId = deviceId?.toString(), expiresAt = expiresAt)

    fun user(deletedAt: OffsetDateTime? = null) = AppUser(
        id = userId,
        name = "김모아",
        email = "moa@example.com",
        password = "encoded",
        termsAgreedAt = OffsetDateTime.now(),
        deletedAt = deletedAt
    )

    beforeEach {
        reset(jwtTokenProvider, refreshTokenRepository, appUserRepository)
        `when`(jwtTokenProvider.createAccessToken(userId)).thenReturn("access")
        `when`(appUserRepository.findByIdForUpdate(userId)).thenReturn(user())
    }

    Given("토큰을 발급할 때") {
        When("사용자가 없거나 탈퇴했으면") {
            Then("401 UNAUTHORIZED이고 토큰을 조회·저장하지 않는다") {
                listOf(null, user(deletedAt = OffsetDateTime.now())).forEach { found ->
                    reset(refreshTokenRepository)
                    `when`(appUserRepository.findByIdForUpdate(userId)).thenReturn(found)

                    val exception = shouldThrow<ApiException> { tokenService.issueTokens(userId) }

                    exception.errorCode shouldBe ErrorCode.UNAUTHORIZED
                    verify(refreshTokenRepository, never()).findAllByUserIdOrderByCreatedAtAscIdAsc(userId)
                    verify(refreshTokenRepository, never()).save(any(RefreshToken::class.java))
                }
            }
        }

        When("토큰을 발급하면") {
            Then("사용자를 잠근 뒤 기존 토큰 수를 확인한다") {
                tokenService.issueTokens(userId)

                val order = inOrder(appUserRepository, refreshTokenRepository)
                order.verify(appUserRepository).findByIdForUpdate(userId)
                order.verify(refreshTokenRepository).findAllByUserIdOrderByCreatedAtAscIdAsc(userId)
            }
        }

        When("기존 토큰이 최대 기기 수보다 적으면") {
            Then("리프레시 토큰은 해시만 30일 만료로 저장하고, 원문과 액세스 토큰을 반환한다") {
                `when`(refreshTokenRepository.findAllByUserIdOrderByCreatedAtAscIdAsc(userId)).thenReturn(listOf(token(1L), token(2L)))

                val tokens = tokenService.issueTokens(userId)

                val captor = ArgumentCaptor.forClass(RefreshToken::class.java)
                verify(refreshTokenRepository).save(captor.capture())
                val saved = captor.value
                saved.userId shouldBe userId
                saved.tokenHash shouldBe sha256(tokens.refreshToken)
                (Duration.between(OffsetDateTime.now().plusDays(30), saved.expiresAt).abs() < Duration.ofMinutes(1)) shouldBe true
                tokens.accessToken shouldBe "access"
                verify(refreshTokenRepository, never()).deleteAllByIdInBatch(anyList())
            }
        }

        When("이미 최대 기기 수(3개)만큼 토큰이 있으면") {
            Then("가장 오래된 토큰 1개를 삭제한 뒤 새 토큰을 저장한다") {
                `when`(refreshTokenRepository.findAllByUserIdOrderByCreatedAtAscIdAsc(userId))
                    .thenReturn(listOf(token(1L), token(2L), token(3L)))

                tokenService.issueTokens(userId)

                val order = inOrder(refreshTokenRepository)
                order.verify(refreshTokenRepository).deleteAllByIdInBatch(listOf(1L))
                order.verify(refreshTokenRepository).save(any(RefreshToken::class.java))
            }
        }

        When("기기 ID 없이 로그인한 토큰을 포함해 3개가 있고 새 기기에서 로그인하면") {
            Then("기기 ID 없는 토큰도 1대로 세어 가장 오래된 토큰을 삭제한다") {
                `when`(refreshTokenRepository.findAllByUserIdOrderByCreatedAtAscIdAsc(userId))
                    .thenReturn(listOf(token(1L), token(2L, deviceId = UUID.randomUUID()), token(3L)))

                tokenService.issueTokens(userId, UUID.randomUUID())

                verify(refreshTokenRepository).deleteAllByIdInBatch(listOf(1L))
            }
        }

        When("매번 발급하면") {
            Then("리프레시 토큰 원문이 서로 다르다") {
                val first = tokenService.issueTokens(userId).refreshToken
                val second = tokenService.issueTokens(userId).refreshToken

                (first == second) shouldBe false
            }
        }
    }

    Given("기기 ID가 저장된 토큰과 저장되지 않은 토큰으로 재발급할 때") {
        val deviceId = UUID.randomUUID()

        listOf("다른 기기 ID" to UUID.randomUUID(), "기기 ID 없음" to null).forEach { (case, requested) ->
            When("기기 ID가 저장된 토큰인데 요청이 '$case'이면") {
                Then("401 UNAUTHORIZED이고 토큰은 삭제하지 않는다") {
                    `when`(refreshTokenRepository.findByTokenHash(sha256("raw"))).thenReturn(token(1L, deviceId = deviceId))

                    shouldThrow<ApiException> { tokenService.reissueTokens("raw", requested) }
                        .errorCode shouldBe ErrorCode.UNAUTHORIZED

                    verify(refreshTokenRepository, never()).deleteAllByIdInBatch(anyList())
                }
            }
        }

        When("같은 기기 ID이면") {
            Then("액세스 토큰을 발급한다") {
                `when`(refreshTokenRepository.findByTokenHash(sha256("raw"))).thenReturn(token(1L, deviceId = deviceId))

                tokenService.reissueTokens("raw", deviceId).accessToken shouldBe "access"
            }
        }

        When("기기 ID가 저장되지 않은 토큰이면") {
            Then("요청에 기기 ID가 없으면 저장하지 않고 액세스 토큰을 발급한다") {
                `when`(refreshTokenRepository.findByTokenHash(sha256("raw"))).thenReturn(token(1L))

                tokenService.reissueTokens("raw").accessToken shouldBe "access"

                verify(refreshTokenRepository, never()).assignDeviceId(anyLong(), anyString())
            }

            Then("기기 ID를 저장하지 못하면(그 사이 삭제되거나 다른 기기의 토큰이 됨) 401 UNAUTHORIZED이다") {
                `when`(refreshTokenRepository.findByTokenHash(sha256("raw"))).thenReturn(token(1L))
                `when`(refreshTokenRepository.assignDeviceId(1L, deviceId.toString())).thenReturn(0)

                shouldThrow<ApiException> { tokenService.reissueTokens("raw", deviceId) }
                    .errorCode shouldBe ErrorCode.UNAUTHORIZED
            }
        }
    }

    Given("리프레시 토큰으로 재발급할 때") {
        val refreshToken = "old-refresh"
        val tokenHash = sha256(refreshToken)

        When("저장된 토큰이 없으면") {
            Then("401 UNAUTHORIZED이고 액세스 토큰을 발급하지 않는다") {
                val exception = shouldThrow<ApiException> { tokenService.reissueTokens(refreshToken) }

                exception.errorCode shouldBe ErrorCode.UNAUTHORIZED
                verify(jwtTokenProvider, never()).createAccessToken(anyLong())
            }
        }

        When("토큰이 만료되었으면") {
            Then("401 UNAUTHORIZED이고 액세스 토큰을 발급하지 않는다") {
                `when`(refreshTokenRepository.findByTokenHash(tokenHash))
                    .thenReturn(token(1L, expiresAt = OffsetDateTime.now().minusMinutes(1)))

                val exception = shouldThrow<ApiException> { tokenService.reissueTokens(refreshToken) }

                exception.errorCode shouldBe ErrorCode.UNAUTHORIZED
                verify(jwtTokenProvider, never()).createAccessToken(anyLong())
            }
        }

        When("사용자 잠금을 기다리는 사이 토큰이 삭제됐으면") {
            Then("401 UNAUTHORIZED이고 액세스 토큰을 발급하지 않는다") {
                `when`(refreshTokenRepository.findByTokenHash(tokenHash)).thenReturn(token(1L), null)

                val exception = shouldThrow<ApiException> { tokenService.reissueTokens(refreshToken) }

                exception.errorCode shouldBe ErrorCode.UNAUTHORIZED
                verify(jwtTokenProvider, never()).createAccessToken(anyLong())
            }
        }

        When("토큰 주인이 탈퇴했으면") {
            Then("401 UNAUTHORIZED이고 액세스 토큰을 발급하지 않는다") {
                `when`(refreshTokenRepository.findByTokenHash(tokenHash)).thenReturn(token(1L))
                `when`(appUserRepository.findByIdForUpdate(userId)).thenReturn(user(deletedAt = OffsetDateTime.now()))

                val exception = shouldThrow<ApiException> { tokenService.reissueTokens(refreshToken) }

                exception.errorCode shouldBe ErrorCode.UNAUTHORIZED
                verify(jwtTokenProvider, never()).createAccessToken(anyLong())
            }
        }

        When("유효한 토큰이면") {
            Then("사용자를 잠근 뒤 토큰을 다시 확인하고, 리프레시 토큰은 그대로 둔 채 액세스 토큰만 새로 발급한다") {
                `when`(refreshTokenRepository.findByTokenHash(tokenHash)).thenReturn(token(1L))

                val tokens = tokenService.reissueTokens(refreshToken)

                tokens.accessToken shouldBe "access"
                tokens.refreshToken shouldBe refreshToken
                val order = inOrder(appUserRepository, refreshTokenRepository)
                order.verify(appUserRepository).findByIdForUpdate(userId)
                order.verify(refreshTokenRepository).findByTokenHash(tokenHash)
                verify(refreshTokenRepository, never()).save(any(RefreshToken::class.java))
                // 재발급 한 번에 사용자 잠금도 한 번
                verify(appUserRepository).findByIdForUpdate(userId)
            }
        }
    }

    Given("로그아웃으로 토큰을 폐기할 때") {
        When("이미 삭제됐거나 다른 사용자의 토큰이어도") {
            Then("예외 없이 요청한 사용자 기준으로 토큰 해시 삭제를 요청한다") {
                `when`(refreshTokenRepository.deleteByTokenHashAndUserId(anyString(), anyLong())).thenReturn(0)

                tokenService.revokeToken(userId, "old-refresh")

                verify(refreshTokenRepository).deleteByTokenHashAndUserId(sha256("old-refresh"), userId)
            }
        }
    }
})
