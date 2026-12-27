package scripts

private data class Box<T>(val value: T)
private sealed interface Result {
    data class Value(val number: Int) : Result
    data object Empty : Result
}

fun computeAnswer(): Int {
    val values = listOf(1, 2, 3).map { Box(it * 7) }
    var total = 0
    for ((value) in values) total += value
    val result: Result = Result.Value(total)
    val nullable: Int? = when (result) {
        is Result.Value -> result.number
        Result.Empty -> null
    }
    var finalized = false
    val answer = try {
        require(nullable != null)
        nullable
    } catch (_: IllegalArgumentException) {
        -1
    } finally {
        finalized = true
    }
    check(finalized)
    return answer
}
