package com.teamani.moamoa.vote.repository

import com.teamani.moamoa.vote.entity.VoteCandidate
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.test.context.ActiveProfiles
import java.time.OffsetDateTime
import java.time.ZoneOffset

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
class VoteCandidateRepositoryTests : BehaviorSpec() {

    override fun extensions() = listOf(SpringExtension)

    @Autowired
    lateinit var voteCandidateRepository: VoteCandidateRepository

    @Autowired
    lateinit var entityManager: EntityManager

    private val firstTime = OffsetDateTime.parse("2026-11-01T19:00:00+09:00")
    private val secondTime = OffsetDateTime.parse("2026-11-02T19:00:00+09:00")

    private fun candidate(scheduleId: Long, meetingTime: OffsetDateTime) =
        VoteCandidate(scheduleId = scheduleId, meetingTime = meetingTime)

    init {
        Given("같은 일정에 같은 후보 시간이 이미 있을 때") {
            When("표기만 다르고 같은 순간인 후보 시간으로 저장하면") {
                Then("같은 후보 시간으로 보고 unique 제약 위반 예외가 발생한다") {
                    voteCandidateRepository.saveAndFlush(candidate(8L, firstTime))

                    shouldThrow<DataIntegrityViolationException> {
                        voteCandidateRepository.saveAndFlush(candidate(8L, firstTime.withOffsetSameInstant(ZoneOffset.UTC)))
                    }
                }
            }
            When("다른 일정이나 다른 후보 시간으로 저장하면") {
                Then("정상 저장된다") {
                    voteCandidateRepository.saveAndFlush(candidate(9L, firstTime))
                    voteCandidateRepository.saveAndFlush(candidate(10L, firstTime))
                    voteCandidateRepository.saveAndFlush(candidate(9L, secondTime))

                    voteCandidateRepository.findAllByScheduleId(9L).size shouldBe 2
                }
            }
        }

        Given("여러 일정에 후보가 있을 때") {
            When("일정 ID로 조회하면") {
                Then("해당 일정의 후보만 같은 순간의 일시로 반환한다") {
                    voteCandidateRepository.saveAll(listOf(candidate(1L, firstTime), candidate(1L, secondTime), candidate(2L, firstTime)))
                    voteCandidateRepository.flush()
                    // 영속성 컨텍스트를 비워 DB에서 다시 읽은 값으로 확인
                    entityManager.clear()

                    voteCandidateRepository.findAllByScheduleId(1L).map { it.meetingTime.toInstant() } shouldContainExactlyInAnyOrder
                        listOf(firstTime.toInstant(), secondTime.toInstant())
                }
            }
            When("일정 ID로 일괄 삭제하면") {
                Then("해당 일정의 후보만 삭제된다") {
                    voteCandidateRepository.saveAll(listOf(candidate(3L, firstTime), candidate(3L, secondTime), candidate(4L, firstTime)))

                    voteCandidateRepository.deleteAllByScheduleId(3L) shouldBe 2

                    voteCandidateRepository.findAllByScheduleId(3L) shouldBe emptyList()
                    voteCandidateRepository.findAllByScheduleId(4L).size shouldBe 1
                }
            }
        }
    }
}
