package local.y700.sensevoice

internal object MelonVoiceChoice {
    private val variants=listOf(
        setOf("1","일","하나","첫째","첫번째","첫","한"),
        setOf("2","이","둘","둘째","두번째","두"),
        setOf("3","삼","셋","셋째","세번째","세")
    )
    fun index(answer:String,count:Int):Int?{
        val token=NameMatcher.norm(answer).trim('.','!','?')
            .removeSuffix("선택해주세요").removeSuffix("선택해줘요").removeSuffix("선택해줘").removeSuffix("요")
            .removeSuffix("선택").removeSuffix("으로").removeSuffix("번")
        return variants.indexOfFirst{token in it}.takeIf{it in 0 until count.coerceIn(0,3)}
    }
}
