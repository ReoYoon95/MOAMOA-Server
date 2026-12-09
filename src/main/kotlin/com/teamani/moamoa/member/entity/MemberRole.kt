package com.teamani.moamoa.member.entity

// 모임 내 구성원 권한 (OWNER: 메인 관리자, 모임마다 1명 / ADMIN: 부관리자 / MEMBER: 일반 구성원)
enum class MemberRole(
    // 관리자 권한 API를 쓸 수 있는지 (메인 관리자와 부관리자)
    val isAdmin: Boolean
) {
    OWNER(true),
    ADMIN(true),
    MEMBER(false),
}
