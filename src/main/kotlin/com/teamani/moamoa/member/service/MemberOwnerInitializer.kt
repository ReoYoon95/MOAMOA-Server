package com.teamani.moamoa.member.service

import com.teamani.moamoa.member.entity.MemberRole
import com.teamani.moamoa.member.repository.MemberRepository
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

// 서버 시작 시 메인 관리자(OWNER)가 없는 모임의 가장 먼저 들어온 부관리자를 메인 관리자로 보정 (P1 이전 데이터, 다시 실행해도 결과가 같음)
// 운영 DB의 member.role CHECK 제약에 OWNER가 없으면 보정이 실패해 서버가 시작되지 않으므로, 배포 전에 제약을 먼저 바꿔야 함
@Component
class MemberOwnerInitializer(
    private val memberRepository: MemberRepository
) : ApplicationRunner {

    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
    override fun run(args: ApplicationArguments) {
        val promoted = memberRepository.promoteFirstAdminToOwnerWhereNoOwner(MemberRole.OWNER, MemberRole.ADMIN)
        if (promoted > 0) {
            log.info("메인 관리자가 없는 모임 보정 count={}", promoted)
        }
    }
}
