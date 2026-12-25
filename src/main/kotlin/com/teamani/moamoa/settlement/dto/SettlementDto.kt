package com.teamani.moamoa.settlement.dto

import com.teamani.moamoa.settlement.entity.PaymentStatus
import com.teamani.moamoa.settlement.entity.SettlementStatus
import com.teamani.moamoa.settlement.entity.SettlementType
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.Size
import jakarta.validation.valueextraction.Unwrapping
import java.time.OffsetDateTime
import java.util.Optional

// 대상 구성원 중복은 Service에서 검증
data class SettlementCreateRequest(
    val scheduleId: Long? = null,

    // 이 정산으로 대체할 취소된 정산 ID (4-12)
    val replacesSettlementId: Long? = null,

    @field:NotBlank(message = "정산명은 필수입니다.")
    @field:Size(max = 50, message = "정산명은 50자 이하여야 합니다.")
    val title: String?,

    @field:NotNull(message = "총 정산 금액은 필수입니다.")
    @field:Positive(message = "총 정산 금액은 0보다 커야 합니다.")
    val totalAmount: Int?,

    @field:NotEmpty(message = "정산 대상 구성원은 1명 이상이어야 합니다.")
    val memberIds: List<Long>?,

    @field:NotBlank(message = "은행명은 필수입니다.")
    @field:Size(max = 20, message = "은행명은 20자 이하여야 합니다.")
    val bankName: String?,

    @field:NotBlank(message = "계좌번호는 필수입니다.")
    @field:Size(max = 30, message = "계좌번호는 30자 이하여야 합니다.")
    val accountNumber: String?,

    @field:NotBlank(message = "예금주는 필수입니다.")
    @field:Size(max = 20, message = "예금주는 20자 이하여야 합니다.")
    val accountHolder: String?,

    @field:NotNull(message = "납부 기한은 필수입니다.")
    val dueAt: OffsetDateTime?,

    // 정산 안내 공지 자동 등록 여부 (보내지 않으면 false)
    val postNotice: Boolean? = null
)

data class SettlementCreateResponse(
    val settlementId: Long,
    val title: String,
    val totalAmount: Int,
    val memberCount: Int,
    val status: SettlementStatus,
    // 공지 자동 연동(#47) 전까지는 항상 null
    val noticeId: Long?
)

// 부분 수정 (4-11): 보내지 않은 필드(null)는 유지, null 전송(Optional.empty)은 scheduleId만 연결 해제이고 나머지는 Service에서 400
// 대상 구성원 비었음·중복은 Service에서 검증
data class SettlementUpdateRequest(
    val scheduleId: Optional<Long>? = null,

    @field:Pattern(regexp = NOT_BLANK_PATTERN, message = "정산명은 공백일 수 없습니다.", payload = [Unwrapping.Unwrap::class])
    @field:Size(max = 50, message = "정산명은 50자 이하여야 합니다.", payload = [Unwrapping.Unwrap::class])
    val title: Optional<String>? = null,

    @field:Positive(message = "총 정산 금액은 0보다 커야 합니다.", payload = [Unwrapping.Unwrap::class])
    val totalAmount: Optional<Int>? = null,

    val memberIds: Optional<List<Long>>? = null,

    @field:Pattern(regexp = NOT_BLANK_PATTERN, message = "은행명은 공백일 수 없습니다.", payload = [Unwrapping.Unwrap::class])
    @field:Size(max = 20, message = "은행명은 20자 이하여야 합니다.", payload = [Unwrapping.Unwrap::class])
    val bankName: Optional<String>? = null,

    @field:Pattern(regexp = NOT_BLANK_PATTERN, message = "계좌번호는 공백일 수 없습니다.", payload = [Unwrapping.Unwrap::class])
    @field:Size(max = 30, message = "계좌번호는 30자 이하여야 합니다.", payload = [Unwrapping.Unwrap::class])
    val accountNumber: Optional<String>? = null,

    @field:Pattern(regexp = NOT_BLANK_PATTERN, message = "예금주는 공백일 수 없습니다.", payload = [Unwrapping.Unwrap::class])
    @field:Size(max = 20, message = "예금주는 20자 이하여야 합니다.", payload = [Unwrapping.Unwrap::class])
    val accountHolder: Optional<String>? = null,

    val dueAt: Optional<OffsetDateTime>? = null
)

data class SettlementUpdateResponse(
    val settlementId: Long,
    val title: String,
    val scheduleId: Long?,
    val totalAmount: Int,
    val memberCount: Int,
    val bankName: String,
    val accountNumber: String,
    val accountHolder: String,
    val dueAt: OffsetDateTime,
    val status: SettlementStatus,
    val noticeId: Long?
)

data class SettlementListResponse(
    val settlements: List<SettlementSummaryResponse>
)

// 대상자가 아닌 구성원은 my* 값이 null
data class SettlementSummaryResponse(
    val settlementId: Long,
    val title: String,
    val scheduleId: Long?,
    val totalAmount: Int,
    val memberCount: Int,
    val dueAt: OffsetDateTime,
    val createdAt: OffsetDateTime,
    val status: SettlementStatus,
    // 취소 일시 (취소되지 않았으면 null)
    val canceledAt: OffsetDateTime?,
    val myAmount: Int?,
    val myPaymentStatus: PaymentStatus?,
    val myConfirmedAt: OffsetDateTime?
)

data class SettlementDetailResponse(
    val settlementId: Long,
    val title: String,
    val scheduleId: Long?,
    // 연결된 일정의 제목·시작 일시 (연결된 일정이 없으면 null)
    val scheduleTitle: String?,
    val scheduleStartAt: OffsetDateTime?,
    val totalAmount: Int,
    val bankName: String,
    val accountNumber: String,
    val accountHolder: String,
    val dueAt: OffsetDateTime,
    val status: SettlementStatus,
    // 정산 종류 (일반 정산 / 정기 회비 회차 정산), 정산 수정(4-11) 제한이 달라 앱이 구분할 때 사용
    val settlementType: SettlementType,
    val noticeId: Long?,
    // 취소 일시·사유 (취소되지 않았거나 사유 없이 취소하면 null)
    val canceledAt: OffsetDateTime?,
    val cancelReason: String?,
    // 이 정산이 대체한 취소된 정산 / 이 취소된 정산을 대체한 정산 (연결이 없으면 null)
    val replacesSettlementId: Long?,
    val replacedBySettlementId: Long?,
    // 대상자가 아니면 null
    val myPayment: MyPaymentResponse?,
    val summary: PaymentSummaryResponse,
    // ADMIN에게만 반환, MEMBER는 null
    val payments: List<PaymentResponse>?
)

// 반려되면 UNPAID로 돌아가고 submittedAt은 남으므로, UNPAID + submittedAt 있음 = 반려됨
data class MyPaymentResponse(
    val paymentId: Long,
    val amount: Int,
    val status: PaymentStatus,
    // 납부 완료를 제출한 일시 (제출 전이면 null)
    val submittedAt: OffsetDateTime?,
    // 승인 일시 (승인 전이면 null, 환불해도 남음)
    val confirmedAt: OffsetDateTime?,
    // 반려 사유 (반려되지 않았거나 사유 없이 반려했으면 null, 다시 제출하면 지워짐)
    val rejectionReason: String?
)

data class PaymentSummaryResponse(
    val totalCount: Int,
    val unpaidCount: Int,
    val pendingCount: Int,
    val paidCount: Int,
    val refundedCount: Int,
    // 완납(PAID) 금액만 합산
    val paidAmount: Int
)

data class PaymentSubmitResponse(
    val paymentId: Long,
    val status: PaymentStatus,
    val submittedAt: OffsetDateTime
)

data class PaymentApproveResponse(
    val paymentId: Long,
    val status: PaymentStatus,
    val confirmedAt: OffsetDateTime
)

// 반려 사유는 선택 입력, 요청 본문 없이 반려해도 됨
data class PaymentRejectRequest(
    @field:Size(max = 255, message = "반려 사유는 255자 이하여야 합니다.")
    val reason: String? = null
)

data class PaymentRejectResponse(
    val paymentId: Long,
    val status: PaymentStatus,
    val rejectionReason: String?
)

data class PaymentResponse(
    val paymentId: Long,
    val memberId: Long,
    // 모임을 나갔거나 탈퇴한 구성원은 "탈퇴한 사용자"
    val userName: String,
    // 모임을 나갔거나 탈퇴했으면 true (미납이어도 승인 가능, 명세 4-5)
    val hasLeftMeeting: Boolean,
    val amount: Int,
    val status: PaymentStatus,
    val submittedAt: OffsetDateTime?,
    // 승인 일시 (승인 전이면 null, 환불해도 남음)
    val confirmedAt: OffsetDateTime?,
    // 반려 사유 (반려되지 않았거나 사유 없이 반려했으면 null, 다시 제출하면 지워짐)
    val rejectionReason: String?,
    val refundedAt: OffsetDateTime?
)

// 취소 사유는 선택 입력, 요청 본문 없이 취소해도 됨
data class SettlementCancelRequest(
    @field:Size(max = 255, message = "취소 사유는 255자 이하여야 합니다.")
    val reason: String? = null
)

data class SettlementCancelResponse(
    val settlementId: Long,
    val status: SettlementStatus,
    val canceledAt: OffsetDateTime,
    val cancelReason: String?,
    // 새 취소 안내 공지 ID (연결된 공지가 없었으면 null)
    val noticeId: Long?
)

data class PaymentRefundResponse(
    val paymentId: Long,
    val status: PaymentStatus,
    val refundedAt: OffsetDateTime
)

private const val NOT_BLANK_PATTERN = "(?s).*\\S.*"
