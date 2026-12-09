package com.teamani.moamoa.settlement.service

import com.teamani.moamoa.meeting.repository.MeetingRepository
import com.teamani.moamoa.member.entity.Member
import com.teamani.moamoa.member.entity.MemberRole
import com.teamani.moamoa.member.repository.MemberRepository
import com.teamani.moamoa.notice.dto.NoticeCreateRequest
import com.teamani.moamoa.notice.service.NoticeService
import com.teamani.moamoa.settlement.entity.CycleType
import com.teamani.moamoa.settlement.entity.RegularDues
import com.teamani.moamoa.settlement.entity.Settlement
import com.teamani.moamoa.settlement.entity.SettlementMember
import com.teamani.moamoa.settlement.repository.RegularDuesRepository
import com.teamani.moamoa.settlement.repository.SettlementMemberRepository
import com.teamani.moamoa.settlement.repository.SettlementRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

// 정기 회비 설정에 따라 회차 정산을 만드는 서비스 (스케줄러가 1분마다 호출)
@Service
class RegularDuesBillingService(
    private val regularDuesRepository: RegularDuesRepository,
    private val settlementRepository: SettlementRepository,
    private val settlementMemberRepository: SettlementMemberRepository,
    private val memberRepository: MemberRepository,
    private val meetingRepository: MeetingRepository,
    private val noticeService: NoticeService
) {

    private val log = LoggerFactory.getLogger(javaClass)

    // 지금 청구할 정기 회비 ID 목록 (청구일이고 발송 시각이 지났으며 이번 회차가 아직 없는 설정, 등록 전 발송 시각의 회차 제외)
    @Transactional(readOnly = true)
    fun findDueRegularDuesIds(now: OffsetDateTime): List<Long> {
        val nowKst = now.withOffsetSameInstant(KST)
        val today = nowKst.toLocalDate()
        val candidates = regularDuesRepository.findAllByIsActiveTrue()
            .filter { isDueAt(it, nowKst) }
            .mapNotNull { regularDues -> regularDues.id?.let { it to billingPeriod(regularDues, today) } }
        if (candidates.isEmpty()) {
            return emptyList()
        }

        // 이미 청구된 (정기 회비, 회차)를 한 번에 조회한 뒤 메모리에서 제외
        val billed = settlementRepository
            .findAllByRegularDuesIdInAndBillingPeriodIn(candidates.map { it.first }, candidates.map { it.second }.toSet())
            .mapTo(HashSet()) { it.regularDuesId to it.billingPeriod }
        return candidates.filterNot { it in billed }.map { it.first }
    }

    // 회차 정산 1건 생성. 정기 회비마다 따로 호출해 한 건이 실패해도 다른 회비 청구는 유지
    // 동시 실행으로 같은 회차가 먼저 저장되면 unique 제약(regular_dues_id, billing_period) 위반으로 전체 롤백
    @Transactional
    fun bill(regularDuesId: Long, now: OffsetDateTime): Long? {
        val nowKst = now.withOffsetSameInstant(KST)
        val billingDate = nowKst.toLocalDate()
        // 수정·삭제와 같은 정기 회비 잠금으로 조회해, 청구 중에 설정이 바뀌거나 삭제되지 않게 함 (먼저 삭제되었으면 null)
        val regularDues = regularDuesRepository.findByIdForUpdate(regularDuesId) ?: return null
        val period = billingPeriod(regularDues, billingDate)

        // 대상 선정 후 설정이 바뀌었을 수 있으므로 현재 설정 기준으로 다시 확인
        // 비활성화되었거나, 청구일·발송 시각이 아니거나, 등록 전에 발송 시각이 지난 회차거나, 이미 청구했거나, 종료된 모임이면 건너뜀
        if (!regularDues.isActive || !isDueAt(regularDues, nowKst) ||
            settlementRepository.existsByRegularDuesIdAndBillingPeriod(regularDuesId, period)
        ) {
            return null
        }
        // 모임 종료와 같은 모임 잠금으로 확인해, 확인 직후 종료되어 종료된 모임에 청구되지 않게 함 (잠금 순서: 정기 회비 → 모임)
        val meeting = meetingRepository.findByIdForUpdate(regularDues.meetingId)
        if (meeting == null || meeting.endedAt != null) {
            return null
        }

        // 청구 시점의 모임 구성원 전체 (신규 가입자는 가입 후 처음 도래하는 회차부터 포함)
        // 모임 나가기와 같은 구성원 잠금으로 조회해, 조회 직후 나간 구성원의 납부 항목이 생기지 않게 함 (잠금 순서: 정기 회비 → 모임 → 구성원)
        val members = memberRepository.findAllByMeetingIdForUpdate(regularDues.meetingId)
        val memberIds = members.mapNotNull { it.id }
        if (memberIds.isEmpty()) {
            return null
        }

        // 총액이 정산 금액 저장 범위(Int)를 넘으면 음수로 저장되지 않도록 청구하지 않음
        // 등록·수정 때 막으므로 이후 구성원이 늘어난 경우만 해당. 재시도로 해결되지 않아 예외 대신 경고 로그로 일시적 실패와 구분
        val totalAmount = regularDues.amount.toLong() * memberIds.size
        if (totalAmount > Int.MAX_VALUE) {
            log.warn(
                "정산 총액 초과로 정기 회비 청구 건너뜀 regularDuesId={}, meetingId={}, memberCount={}, amount={}",
                regularDuesId, regularDues.meetingId, memberIds.size, regularDues.amount
            )
            return null
        }

        return createPeriodSettlement(regularDues, members, billingDate, period, dueAt(billingDate, regularDues.dueDays))
    }

    // 등록 시 이번 회차 청구 (4-7 billCurrentPeriod): 이번 회차 청구일·발송 시각이 이미 지났으면 바로 회차 정산 생성
    // 아직 안 지났으면 만들지 않고 스케줄러가 평소대로 청구. 지났으면 스케줄러는 "등록 전에 발송 시각이 지난 회차"로 건너뛰어 중복 없음
    // 등록(4-7)과 같은 트랜잭션이라 공지 생성이 실패하면 등록도 함께 롤백. 총액 상한은 등록에서 이미 확인
    @Transactional
    fun billCurrentPeriodOnRegistration(regularDues: RegularDues, now: OffsetDateTime): Boolean {
        val nowKst = now.withOffsetSameInstant(KST)
        val billingDate = currentPeriodBillingDate(regularDues, nowKst.toLocalDate())
        if (OffsetDateTime.of(billingDate, regularDues.sendTime, KST).isAfter(nowKst)) {
            return false
        }

        // 자동 청구와 같이 구성원 잠금으로 조회 (모임 나가기와 순서대로 처리)
        val members = memberRepository.findAllByMeetingIdForUpdate(regularDues.meetingId)
        // 원래 기한(청구일 + dueDays일 23:59)이 이미 지났으면 오늘부터 dueDays일 (다음 청구일을 넘어도 상한 없음)
        val originalDueAt = dueAt(billingDate, regularDues.dueDays)
        val dueAt = if (originalDueAt.isBefore(nowKst)) dueAt(nowKst.toLocalDate(), regularDues.dueDays) else originalDueAt
        createPeriodSettlement(regularDues, members, billingDate, billingPeriod(regularDues, billingDate), dueAt)
        return true
    }

    // 회차 정산·납부 항목(1인당 금액 고정)·안내 공지 생성 (자동 청구와 등록 시 이번 회차 청구 공통)
    private fun createPeriodSettlement(
        regularDues: RegularDues,
        members: List<Member>,
        billingDate: LocalDate,
        period: LocalDate,
        dueAt: OffsetDateTime
    ): Long {
        val regularDuesId = checkNotNull(regularDues.id) { "정기 회비 식별자가 없습니다." }
        val memberIds = members.mapNotNull { it.id }
        val settlement = settlementRepository.save(
            Settlement(
                meetingId = regularDues.meetingId,
                regularDuesId = regularDuesId,
                title = regularDues.title,
                totalAmount = Math.multiplyExact(regularDues.amount, memberIds.size),
                bankName = regularDues.bankName,
                accountNumber = regularDues.accountNumber,
                accountHolder = regularDues.accountHolder,
                dueAt = dueAt,
                billingPeriod = period
            )
        )
        val settlementId = checkNotNull(settlement.id) { "정산 식별자가 생성되지 않았습니다." }
        settlementMemberRepository.saveAll(
            memberIds.map { SettlementMember(settlementId = settlementId, memberId = it, amount = regularDues.amount) }
        )

        // 공지 작성자는 정기 회비를 등록한 관리자, 그 관리자가 모임을 떠났거나 일반 구성원으로 해임되었으면 메인 관리자
        // 구성원 잠금으로 조회한 목록에서 고르므로 역할 변경·모임 나가기와 순서대로 처리됨. 제목 날짜는 원래 청구일
        if (regularDues.postNotice) {
            val authorMemberId = members.firstOrNull { it.id == regularDues.createdBy && it.role.isAdmin }?.id
                ?: checkNotNull(members.firstOrNull { it.role == MemberRole.OWNER }?.id) { "메인 관리자가 없는 모임입니다." }
            val notice = noticeService.createNoticeByMember(
                regularDues.meetingId,
                authorMemberId,
                regularDuesNotice(regularDues, settlement, billingDate)
            )
            settlement.noticeId = notice.noticeId
        }

        // TODO: 푸시 알림 - 청구 대상 구성원에게 회비 납부 요청 알림 발송

        return settlementId
    }

    // 납부 기한: 기준일 + dueDays일 23:59(KST)
    private fun dueAt(date: LocalDate, dueDays: Int): OffsetDateTime =
        OffsetDateTime.of(date.plusDays(dueDays.toLong()), DUE_TIME, KST)

    // 청구일이고 발송 시각이 지났으며 등록 전에 발송 시각이 지난 회차가 아님 (대상 선정과 청구 직전에 같은 기준으로 확인)
    private fun isDueAt(regularDues: RegularDues, nowKst: OffsetDateTime): Boolean {
        val today = nowKst.toLocalDate()
        return isBillingDay(regularDues, today) && !nowKst.toLocalTime().isBefore(regularDues.sendTime) &&
            isRegisteredBySendTime(regularDues, today)
    }

    // 첫 회차 판단: 등록 시각이 그날 발송 시각 이후면 이번 회차는 건너뛰고 다음 청구일부터 청구 (등록 일시가 없는 기존 설정은 청구)
    private fun isRegisteredBySendTime(regularDues: RegularDues, billingDate: LocalDate): Boolean {
        val createdAt = regularDues.createdAt ?: return true
        return !OffsetDateTime.of(billingDate, regularDues.sendTime, KST).isBefore(createdAt)
    }

    private fun regularDuesNotice(regularDues: RegularDues, settlement: Settlement, billingDate: LocalDate) =
        NoticeCreateRequest(
            title = "[회비] ${regularDues.title} (${billingLabel(regularDues.cycleType, billingDate)})".take(NOTICE_TITLE_MAX_LENGTH),
            content = "회비명: ${regularDues.title}\n" +
                "1인당 금액: ${"%,d".format(Locale.KOREA, regularDues.amount)}원\n" +
                "입금 계좌: ${regularDues.bankName} ${regularDues.accountNumber} (${regularDues.accountHolder})\n" +
                "납부 기한: ${settlement.dueAt.withOffsetSameInstant(KST).format(NOTICE_DUE_AT_FORMAT)}"
        )

    companion object {
        // 청구 날짜·시각 판단과 납부 기한은 KST 기준
        private val KST: ZoneOffset = ZoneOffset.ofHours(9)
        private val DUE_TIME: LocalTime = LocalTime.of(23, 59)
        private const val NOTICE_TITLE_MAX_LENGTH = 50
        private val NOTICE_DUE_AT_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    }
}

// 오늘이 청구일인지 확인 (MONTHLY: 지정일 또는 말일(LAST), WEEKLY: 지정 요일)
internal fun isBillingDay(regularDues: RegularDues, date: LocalDate): Boolean =
    when (regularDues.cycleType) {
        CycleType.MONTHLY ->
            if (regularDues.cycleDay == "LAST") date.dayOfMonth == date.lengthOfMonth()
            else date.dayOfMonth == regularDues.cycleDay.toInt()
        CycleType.WEEKLY -> date.dayOfWeek == weeklyDay(regularDues.cycleDay)
    }

// 이번 회차의 청구일 (MONTHLY: 이번 달 지정일·말일, WEEKLY: 이번 주(월~일)의 지정 요일). 오늘보다 뒤일 수 있음
internal fun currentPeriodBillingDate(regularDues: RegularDues, today: LocalDate): LocalDate =
    when (regularDues.cycleType) {
        CycleType.MONTHLY ->
            if (regularDues.cycleDay == "LAST") today.withDayOfMonth(today.lengthOfMonth())
            else today.withDayOfMonth(regularDues.cycleDay.toInt())
        CycleType.WEEKLY ->
            today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).with(TemporalAdjusters.nextOrSame(weeklyDay(regularDues.cycleDay)))
    }

// 회차 기준일 (MONTHLY: 해당 월 1일, WEEKLY: 해당 주 월요일). 지정일·요일을 바꿔도 같은 기간이면 같은 값
internal fun billingPeriod(regularDues: RegularDues, date: LocalDate): LocalDate =
    when (regularDues.cycleType) {
        CycleType.MONTHLY -> date.withDayOfMonth(1)
        CycleType.WEEKLY -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    }

// 공지 제목의 청구일 표시. 몇 월분인지 단정하지 않도록 청구일을 쓰고, 매주는 그 달의 몇 번째 청구인지 함께 표시
// (예: 2026년 9월 25일 / 2026년 10월 28일, 5주차)
internal fun billingLabel(cycleType: CycleType, billingDate: LocalDate): String {
    val date = billingDate.format(BILLING_DATE_FORMAT)
    return when (cycleType) {
        CycleType.MONTHLY -> date
        CycleType.WEEKLY -> "$date, ${(billingDate.dayOfMonth - 1) / DAYS_PER_WEEK + 1}주차"
    }
}

private const val DAYS_PER_WEEK = 7
private val BILLING_DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy년 M월 d일")

// MON~SUN을 요일로 변환
private fun weeklyDay(cycleDay: String): DayOfWeek =
    DayOfWeek.entries.first { it.name.startsWith(cycleDay) }
