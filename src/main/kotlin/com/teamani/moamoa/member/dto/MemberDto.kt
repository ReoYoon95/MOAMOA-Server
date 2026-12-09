package com.teamani.moamoa.member.dto

import com.teamani.moamoa.member.entity.MemberRole
import com.teamani.moamoa.user.entity.ProfileColor
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern

data class MemberListResponse(
    val members: List<MemberSummaryResponse>
)

data class MemberSummaryResponse(
    val memberId: Long,
    val userName: String,
    val profileColor: ProfileColor,
    val role: MemberRole
)

data class MemberLeaveResponse(
    val meetingId: Long
)

// 역할은 허용 값이 아닐 때 JSON_PARSE_ERROR가 아닌 VALIDATION_ERROR가 되도록 문자열로 받아 검증
data class MemberRoleUpdateRequest(
    @field:NotNull(message = "역할은 필수입니다.")
    @field:Pattern(regexp = "OWNER|ADMIN|MEMBER", message = "역할은 OWNER, ADMIN, MEMBER 중 하나여야 합니다.")
    val role: String?
)

data class MemberRoleUpdateResponse(
    val memberId: Long,
    val role: MemberRole,
    // 요청한 메인 관리자의 바뀐 역할 (메인 관리자를 넘기면 ADMIN)
    val myRole: MemberRole
)
