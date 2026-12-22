package com.teamani.moamoa.vote.repository

import com.teamani.moamoa.vote.entity.VoteSubmission
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.test.context.ActiveProfiles
import java.time.OffsetDateTime

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
class VoteSubmissionRepositoryTests : BehaviorSpec() {

    override fun extensions() = listOf(SpringExtension)

    @Autowired
    lateinit var voteSubmissionRepository: VoteSubmissionRepository

    @Autowired
    lateinit var entityManager: EntityManager

    private val submittedAt = OffsetDateTime.parse("2026-10-24T10:00:00+09:00")

    private fun submission(scheduleId: Long, memberId: Long) =
        VoteSubmission(scheduleId = scheduleId, memberId = memberId, submittedAt = submittedAt)

    init {
        Given("같은 구성원의 제출 기록이 이미 있을 때") {
            When("같은 일정으로 다시 저장하면") {
                Then("unique 제약 위반 예외가 발생한다") {
                    voteSubmissionRepository.saveAndFlush(submission(1L, 500L))

                    shouldThrow<DataIntegrityViolationException> {
                        voteSubmissionRepository.saveAndFlush(submission(1L, 500L))
                    }
                }
            }
        }

        Given("여러 일정에 제출 기록이 있을 때") {
            When("일정·구성원으로 조회하면") {
                Then("해당 제출 기록을 같은 순간의 제출 일시로 반환하고 없으면 null이다") {
                    voteSubmissionRepository.saveAndFlush(submission(2L, 100L))
                    // 영속성 컨텍스트를 비워 DB에서 다시 읽은 값으로 확인
                    entityManager.clear()

                    voteSubmissionRepository.findByScheduleIdAndMemberId(2L, 100L)
                        .shouldNotBeNull().submittedAt.toInstant() shouldBe submittedAt.toInstant()
                    voteSubmissionRepository.findByScheduleIdAndMemberId(2L, 200L).shouldBeNull()
                }
            }
            When("구성원 ID로 일괄 삭제하면") {
                Then("모든 일정에서 그 구성원의 제출 기록만 삭제된다") {
                    voteSubmissionRepository.saveAll(listOf(submission(3L, 300L), submission(4L, 300L), submission(3L, 400L)))

                    voteSubmissionRepository.deleteAllByMemberId(300L) shouldBe 2

                    voteSubmissionRepository.findAllByScheduleId(3L).map { it.memberId } shouldContainExactlyInAnyOrder listOf(400L)
                    voteSubmissionRepository.findAllByScheduleId(4L) shouldBe emptyList()
                }
            }
            When("일정 ID로 일괄 삭제하면") {
                Then("해당 일정의 제출 기록만 삭제된다") {
                    voteSubmissionRepository.saveAll(listOf(submission(5L, 100L), submission(5L, 200L), submission(6L, 100L)))

                    voteSubmissionRepository.deleteAllByScheduleId(5L) shouldBe 2

                    voteSubmissionRepository.findAllByScheduleId(5L) shouldBe emptyList()
                    voteSubmissionRepository.findAllByScheduleId(6L).map { it.memberId } shouldContainExactlyInAnyOrder listOf(100L)
                }
            }
        }
    }
}
