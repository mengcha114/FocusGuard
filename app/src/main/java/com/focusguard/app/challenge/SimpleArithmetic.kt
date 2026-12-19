package com.focusguard.app.challenge

import kotlin.random.Random

/**
 * 轻量验证题：三位数 + 三位数。
 *
 * 设置、应用管控、修改 API 这类影响较小的操作不再用高难题，
 * 避免"改个设置还要做高考题"。这类题 kind=arith3，**不记入错题本**。
 */
object SimpleArithmetic {

    const val KIND = "arith3"

    fun next(): ChallengeQuestion {
        val a = Random.nextInt(100, 1000)
        val b = Random.nextInt(100, 1000)
        return ChallengeQuestion(
            question = "$a + $b = ?",
            answer = (a + b).toString(),
            explanation = "",
            kind = KIND,
            timeLimitSec = 90
        )
    }
}
