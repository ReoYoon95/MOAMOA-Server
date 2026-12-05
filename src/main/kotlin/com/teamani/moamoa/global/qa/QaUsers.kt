package com.teamani.moamoa.global.qa

// QA 모드의 QA 사용자 번호·이메일·이름과 요청자 지정 헤더 규칙 정의
object QaUsers {

    const val HEADER = "X-QA-User"
    const val DEFAULT_NUMBER = 1
    const val COUNT = 3

    val NUMBERS = 1..COUNT

    fun email(number: Int): String = "qa$number@moamoa.test"

    fun name(number: Int): String = "QA 사용자$number"
}
