package com.teamani.moamoa.user.repository

import com.teamani.moamoa.user.entity.RefreshToken
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query

interface RefreshTokenRepository : JpaRepository<RefreshToken, Long> {

    fun findByTokenHash(tokenHash: String): RefreshToken?

    // 발급 순서대로 조회 (발급 시각이 같으면 먼저 만든 토큰 먼저)
    fun findAllByUserIdOrderByCreatedAtAscIdAsc(userId: Long): List<RefreshToken>

    // 이 토큰 말고 같은 기기의 다른 토큰이 있는지 확인
    fun existsByUserIdAndDeviceIdAndIdNot(userId: Long, deviceId: String, id: Long): Boolean

    // 재발급: 기기 ID 없이 로그인한 토큰에 기기 ID 저장 (이미 삭제됐거나 다른 기기의 토큰이 됐으면 0)
    @Modifying(flushAutomatically = true)
    @Query("update RefreshToken r set r.deviceId = :deviceId where r.id = :id and (r.deviceId is null or r.deviceId = :deviceId)")
    fun assignDeviceId(id: Long, deviceId: String): Int

    // 로그아웃: 요청한 사용자의 토큰일 때만 삭제 (다른 사용자의 토큰이면 삭제하지 않음)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from RefreshToken r where r.tokenHash = :tokenHash and r.userId = :userId")
    fun deleteByTokenHashAndUserId(tokenHash: String, userId: Long): Int

    // 비밀번호 재설정: 해당 사용자의 모든 기기 토큰 삭제 (잠근 사용자 엔티티가 계속 관리되도록 영속성 컨텍스트는 비우지 않음)
    @Modifying(flushAutomatically = true)
    @Query("delete from RefreshToken r where r.userId = :userId")
    fun deleteAllByUserId(userId: Long): Int
}
