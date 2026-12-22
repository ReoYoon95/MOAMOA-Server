package com.teamani.moamoa.vote.repository

import com.teamani.moamoa.vote.entity.VoteCandidate
import com.teamani.moamoa.vote.entity.VoteSelection
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.test.context.ActiveProfiles
import java.time.OffsetDateTime

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
class VoteSelectionRepositoryTests : BehaviorSpec() {

    override fun extensions() = listOf(SpringExtension)

    @Autowired
    lateinit var voteSelectionRepository: VoteSelectionRepository

    @Autowired
    lateinit var voteCandidateRepository: VoteCandidateRepository

    private val firstTime = OffsetDateTime.parse("2026-11-01T19:00:00+09:00")
    private val secondTime = OffsetDateTime.parse("2026-11-02T19:00:00+09:00")

    // 일정의 후보 2개를 저장하고 후보 ID를 시간 순으로 반환
    private fun candidateIds(scheduleId: Long): List<Long> =
        voteCandidateRepository.saveAll(
            listOf(firstTime, secondTime).map { VoteCandidate(scheduleId = scheduleId, meetingTime = it) }
        ).map { checkNotNull(it.id) }

    private fun selection(candidateId: Long, memberId: Long) = VoteSelection(candidateId = candidateId, memberId = memberId)

    init {
        Given("같은 구성원이 같은 후보를 이미 골랐을 때") {
            When("같은 후보로 다시 저장하면") {
                Then("unique 제약 위반 예외가 발생한다") {
                    val (first) = candidateIds(1L)
                    voteSelectionRepository.saveAndFlush(selection(first, 500L))

                    shouldThrow<DataIntegrityViolationException> {
                        voteSelectionRepository.saveAndFlush(selection(first, 500L))
                    }
                }
            }
        }

        Given("여러 일정에 구성원 선택이 있을 때") {
            When("일정 ID로 조회하면") {
                Then("그 일정 후보에 대한 선택만 반환한다") {
                    val (first, second) = candidateIds(2L)
                    val (other) = candidateIds(3L)
                    voteSelectionRepository.saveAll(
                        listOf(selection(first, 100L), selection(second, 100L), selection(first, 200L), selection(other, 100L))
                    )

                    voteSelectionRepository.findAllByScheduleId(2L).map { it.candidateId to it.memberId } shouldContainExactlyInAnyOrder
                        listOf(first to 100L, second to 100L, first to 200L)
                }
            }
            When("일정·구성원으로 일괄 삭제하면") {
                Then("그 구성원의 그 일정 선택만 삭제된다") {
                    val (first, second) = candidateIds(4L)
                    val (other) = candidateIds(5L)
                    voteSelectionRepository.saveAll(
                        listOf(selection(first, 100L), selection(second, 100L), selection(first, 200L), selection(other, 100L))
                    )

                    voteSelectionRepository.deleteAllByScheduleIdAndMemberId(4L, 100L) shouldBe 2

                    voteSelectionRepository.findAllByScheduleId(4L).map { it.memberId } shouldContainExactlyInAnyOrder listOf(200L)
                    voteSelectionRepository.findAllByScheduleId(5L).map { it.memberId } shouldContainExactlyInAnyOrder listOf(100L)
                }
            }
            When("구성원 ID로 일괄 삭제하면") {
                Then("모든 일정에서 그 구성원의 선택만 삭제된다") {
                    val (first) = candidateIds(6L)
                    val (other) = candidateIds(7L)
                    voteSelectionRepository.saveAll(listOf(selection(first, 300L), selection(other, 300L), selection(first, 400L)))

                    voteSelectionRepository.deleteAllByMemberId(300L) shouldBe 2

                    voteSelectionRepository.findAllByScheduleId(6L).map { it.memberId } shouldContainExactlyInAnyOrder listOf(400L)
                    voteSelectionRepository.findAllByScheduleId(7L) shouldBe emptyList()
                }
            }
            When("일정 ID로 일괄 삭제하면") {
                Then("그 일정 후보에 대한 선택만 삭제된다") {
                    val (first, second) = candidateIds(8L)
                    val (other) = candidateIds(9L)
                    voteSelectionRepository.saveAll(listOf(selection(first, 100L), selection(second, 200L), selection(other, 100L)))

                    voteSelectionRepository.deleteAllByScheduleId(8L) shouldBe 2

                    voteSelectionRepository.findAllByScheduleId(8L) shouldBe emptyList()
                    voteSelectionRepository.findAllByScheduleId(9L).map { it.memberId } shouldContainExactlyInAnyOrder listOf(100L)
                }
            }
        }
    }
}
