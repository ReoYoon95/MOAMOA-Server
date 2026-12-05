package com.teamani.moamoa.settlement.service

import com.teamani.moamoa.global.exception.ApiException
import com.teamani.moamoa.global.exception.ErrorCode
import com.teamani.moamoa.member.repository.MemberRepository
import com.teamani.moamoa.member.service.MemberService
import com.teamani.moamoa.settlement.dto.RegularDuesCreateRequest
import com.teamani.moamoa.settlement.dto.RegularDuesCreateResponse
import com.teamani.moamoa.settlement.dto.RegularDuesDeleteResponse
import com.teamani.moamoa.settlement.dto.RegularDuesListResponse
import com.teamani.moamoa.settlement.dto.RegularDuesResponse
import com.teamani.moamoa.settlement.dto.RegularDuesUpdateRequest
import com.teamani.moamoa.settlement.dto.RegularDuesUpdateResponse
import com.teamani.moamoa.settlement.entity.CycleType
import com.teamani.moamoa.settlement.entity.RegularDues
import com.teamani.moamoa.settlement.repository.RegularDuesRepository
import com.teamani.moamoa.settlement.repository.SettlementRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Optional

@Service
class RegularDuesService(
    private val regularDuesRepository: RegularDuesRepository,
    private val settlementRepository: SettlementRepository,
    private val memberRepository: MemberRepository,
    private val memberService: MemberService,
    private val regularDuesBillingService: RegularDuesBillingService,
    private val settlementService: SettlementService
) {

    @Transactional
    fun createRegularDues(meetingId: Long, userId: Long, request: RegularDuesCreateRequest): RegularDuesCreateResponse {
        // 요청만으로 판단할 수 있는 오류(400)를 권한 검증보다 먼저 확인 (명세 공통 오류 순서)
        val cycleType = CycleType.valueOf(requireNotNull(request.cycleType) { "반복 주기는 필수입니다." })
        val cycleDay = requireNotNull(request.cycleDay) { "반복 지정일은 필수입니다." }
        validateCycleDay(cycleType, cycleDay)

        // 모임 없음·종료 404 → 구성원 아님·ADMIN 아님 403, 등록자(자동 청구 공지 작성자)는 요청한 관리자의 구성원 ID
        val memberId = checkNotNull(memberService.validateAdmin(meetingId, userId).id) { "구성원 식별자가 없습니다." }
        val amount = requireNotNull(request.amount) { "회비 금액은 필수입니다." }
        validateTotalAmount(meetingId, amount)

        val regularDues = regularDuesRepository.save(
            RegularDues(
                meetingId = meetingId,
                createdBy = memberId,
                title = requireNotNull(request.title) { "회비명은 필수입니다." },
                amount = amount,
                cycleType = cycleType,
                cycleDay = cycleDay,
                sendTime = request.sendTime?.let { LocalTime.parse(it, SEND_TIME_INPUT_FORMAT) } ?: RegularDues.DEFAULT_SEND_TIME,
                dueDays = requireNotNull(request.dueDays) { "납부 기한 일수는 필수입니다." },
                bankName = requireNotNull(request.bankName) { "은행명은 필수입니다." },
                accountNumber = requireNotNull(request.accountNumber) { "계좌번호는 필수입니다." },
                accountHolder = requireNotNull(request.accountHolder) { "예금주는 필수입니다." },
                postNotice = request.postNotice ?: false
            )
        )
        // 등록 시각 기준으로 판단해, 스케줄러의 "등록 전에 발송 시각이 지난 회차는 건너뜀" 판단과 어긋나지 않게 함
        val currentPeriodBilled = request.billCurrentPeriod == true &&
            regularDuesBillingService.billCurrentPeriodOnRegistration(regularDues, regularDues.createdAt ?: OffsetDateTime.now())

        return RegularDuesCreateResponse(
            regularDuesId = checkNotNull(regularDues.id) { "정기 회비 식별자가 생성되지 않았습니다." },
            title = regularDues.title,
            isActive = regularDues.isActive,
            currentPeriodBilled = currentPeriodBilled
        )
    }

    @Transactional(readOnly = true)
    fun getRegularDuesList(meetingId: Long, userId: Long): RegularDuesListResponse {
        // 모임 없음·종료 404 → 구성원 아님 403
        memberService.validateMember(meetingId, userId)

        return RegularDuesListResponse(
            regularDues = regularDuesRepository.findAllByMeetingIdOrderByIdAsc(meetingId).map { toResponse(it) }
        )
    }

    @Transactional
    fun updateRegularDues(
        meetingId: Long,
        userId: Long,
        regularDuesId: Long,
        request: RegularDuesUpdateRequest
    ): RegularDuesUpdateResponse {
        // 요청만으로 판단할 수 있는 오류(400)를 권한 검증보다 먼저 확인 (명세 공통 오류 순서)
        // 모든 항목이 필수라 null로 보내면 비우지 않고 400
        val title = request.title.valueOrKeep("회비명")
        val cycleType = request.cycleType.valueOrKeep("반복 주기")?.let { CycleType.valueOf(it) }
        val cycleDay = request.cycleDay.valueOrKeep("반복 지정일")
        val amount = request.amount.valueOrKeep("회비 금액")
        val sendTime = request.sendTime.valueOrKeep("발송 시간")?.let { LocalTime.parse(it, SEND_TIME_INPUT_FORMAT) }
        val dueDays = request.dueDays.valueOrKeep("납부 기한 일수")
        val bankName = request.bankName.valueOrKeep("은행명")
        val accountNumber = request.accountNumber.valueOrKeep("계좌번호")
        val accountHolder = request.accountHolder.valueOrKeep("예금주")
        val postNotice = request.postNotice.valueOrKeep("공지 자동 발행 여부")
        val isActive = request.isActive.valueOrKeep("활성화 여부")
        if (cycleType != null && cycleDay == null) {
            throw ApiException(ErrorCode.VALIDATION_ERROR, "반복 주기를 바꿀 때는 반복 지정일도 함께 보내야 합니다.")
        }
        // 주기와 지정일을 함께 보내면 기존 회비 없이도 조합을 판단할 수 있어 등록(4-7)과 같이 먼저 확인
        if (cycleType != null && cycleDay != null) {
            validateCycleDay(cycleType, cycleDay)
        }

        // 모임 없음·종료 404 → 구성원 아님·ADMIN 아님 403, 이번 회차 반영 시 새 공지 작성자는 수정한 관리자
        val editorMemberId = checkNotNull(memberService.validateAdmin(meetingId, userId).id) { "구성원 식별자가 없습니다." }

        // 자동 청구와 같은 정기 회비 잠금으로 조회해, 청구 중이면 끝난 뒤 수정 (청구는 바뀐 설정으로 다시 확인)
        val regularDues = regularDuesRepository.findByIdAndMeetingIdForUpdate(regularDuesId, meetingId)
            ?: throw ApiException(ErrorCode.NOT_FOUND, "정기 회비를 찾을 수 없습니다.")

        // 매주·매월은 회차 기준일(그 주 월요일·그 달 1일)이 같은 날로 겹칠 수 있어, 바꾸면 회차가 빠질 수 있음 → 삭제 후 새로 등록
        if (cycleType != null && cycleType != regularDues.cycleType) {
            throw ApiException(ErrorCode.VALIDATION_ERROR, "반복 주기는 바꿀 수 없습니다. 삭제 후 새로 등록해 주세요.")
        }
        // 지정일만 보내면 기존 반복 주기를 알아야 하므로 회비 조회 뒤 기존 주기 기준으로 검증
        if (cycleDay != null && cycleType == null) {
            validateCycleDay(regularDues.cycleType, cycleDay)
        }
        if (amount != null) {
            validateTotalAmount(meetingId, amount)
        }

        // 이번 회차 반영 때 실제로 바뀐 항목만 적용하도록 수정 전 값 보관
        val beforeTitle = regularDues.title
        val beforeAmount = regularDues.amount
        val beforeAccount = Triple(regularDues.bankName, regularDues.accountNumber, regularDues.accountHolder)
        // 변경 감지(Dirty Checking)로 트랜잭션 종료 시 반영, 이미 생성된 회차 정산은 바뀌지 않음
        regularDues.update(
            title = title,
            amount = amount,
            cycleType = cycleType,
            cycleDay = cycleDay,
            sendTime = sendTime,
            dueDays = dueDays,
            bankName = bankName,
            accountNumber = accountNumber,
            accountHolder = accountHolder,
            postNotice = postNotice,
            isActive = isActive
        )

        // 이번 회차 반영 (정기 회비 잠금을 잡은 상태라 잠금 순서: 정기 회비 → 공지 → 정산)
        val currentSettlementApplied = if (request.applyToCurrentSettlement == true) {
            val changes = RegularDuesChanges(
                title = regularDues.title != beforeTitle,
                amount = regularDues.amount != beforeAmount,
                account = Triple(regularDues.bankName, regularDues.accountNumber, regularDues.accountHolder) != beforeAccount
            )
            settlementService.applyRegularDuesToCurrentSettlement(regularDues, editorMemberId, OffsetDateTime.now(), changes)
        } else {
            null
        }

        val response = toResponse(regularDues)
        return RegularDuesUpdateResponse(
            regularDuesId = response.regularDuesId,
            title = response.title,
            amount = response.amount,
            cycleType = response.cycleType,
            cycleDay = response.cycleDay,
            sendTime = response.sendTime,
            dueDays = response.dueDays,
            bankName = response.bankName,
            accountNumber = response.accountNumber,
            accountHolder = response.accountHolder,
            isActive = response.isActive,
            postNotice = response.postNotice,
            currentSettlementApplied = currentSettlementApplied
        )
    }

    @Transactional
    fun deleteRegularDues(meetingId: Long, userId: Long, regularDuesId: Long): RegularDuesDeleteResponse {
        // 모임 없음·종료 404 → 구성원 아님·ADMIN 아님 403
        memberService.validateAdmin(meetingId, userId)

        // 연결 해제 전에 자동 청구와 같은 잠금을 잡아, 청구 중에 만들어진 회차 정산까지 연결을 해제
        val regularDues = regularDuesRepository.findByIdAndMeetingIdForUpdate(regularDuesId, meetingId)
            ?: throw ApiException(ErrorCode.NOT_FOUND, "정기 회비를 찾을 수 없습니다.")

        // 이미 생성된 회차의 정산·납부 내역은 유지하고 연결만 해제한 뒤 삭제
        settlementRepository.clearRegularDuesId(regularDuesId)
        regularDuesRepository.delete(regularDues)

        return RegularDuesDeleteResponse(regularDuesId = regularDuesId)
    }

    private fun toResponse(regularDues: RegularDues): RegularDuesResponse =
        RegularDuesResponse(
            regularDuesId = checkNotNull(regularDues.id) { "정기 회비 식별자가 없습니다." },
            title = regularDues.title,
            amount = regularDues.amount,
            cycleType = regularDues.cycleType,
            cycleDay = regularDues.cycleDay,
            sendTime = regularDues.sendTime.format(SEND_TIME_FORMAT),
            dueDays = regularDues.dueDays,
            bankName = regularDues.bankName,
            accountNumber = regularDues.accountNumber,
            accountHolder = regularDues.accountHolder,
            isActive = regularDues.isActive,
            postNotice = regularDues.postNotice
        )

    // 보내지 않았으면(null) 기존 값 유지, null을 보냈으면(Optional.empty) 400
    private fun <T : Any> Optional<T>?.valueOrKeep(name: String): T? =
        this?.orElseThrow { ApiException(ErrorCode.VALIDATION_ERROR, "${name}은(는) 비울 수 없습니다.") }

    // 반복 주기별 지정일 검증 (WEEKLY: MON~SUN, MONTHLY: 1~28 또는 LAST)
    private fun validateCycleDay(cycleType: CycleType, cycleDay: String) {
        val valid = when (cycleType) {
            CycleType.WEEKLY -> cycleDay in WEEKLY_DAYS
            CycleType.MONTHLY -> cycleDay == "LAST" || cycleDay in MONTHLY_DAYS
        }
        if (!valid) {
            throw ApiException(ErrorCode.VALIDATION_ERROR, "반복 지정일이 반복 주기에 맞지 않습니다.")
        }
    }

    // 회차 정산 총액(1인당 금액 × 지금 구성원 수)이 정산 총액 최대값을 넘으면 청구할 수 없으므로 등록·수정 때 바로 400
    private fun validateTotalAmount(meetingId: Long, amount: Int) {
        if (amount.toLong() * memberRepository.countByMeetingId(meetingId) > Int.MAX_VALUE) {
            throw ApiException(ErrorCode.VALIDATION_ERROR, "1인당 금액 × 구성원 수가 정산 총액 최대값(2,147,483,647원)을 넘습니다.")
        }
    }

    companion object {
        private val WEEKLY_DAYS = setOf("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN")
        private val MONTHLY_DAYS = (1..28).map { it.toString() }.toSet()
        // 요청은 9:00·09:00 모두 허용, 응답은 09:00
        private val SEND_TIME_INPUT_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("H:mm")
        private val SEND_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    }
}
