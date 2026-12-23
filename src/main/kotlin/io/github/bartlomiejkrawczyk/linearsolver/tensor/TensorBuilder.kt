package io.github.bartlomiejkrawczyk.linearsolver.tensor

import io.github.bartlomiejkrawczyk.linearsolver.model.cartesianProduct

/** Creates one value per key combination, passing each a name such as `prefix_key1_key2`. */
@Suppress("UNCHECKED_CAST")
internal fun <T, V : Any> buildTensor(
    tensorKeys: List<List<T>>,
    namePrefix: String?,
    provider: (String) -> V,
): NamedTensor<T, V> {
    val values = mutableMapOf<T, Any>()

    for (tuple in cartesianProduct(tensorKeys)) {
        val name = (namePrefix ?: "x") + "_" + tuple.joinToString("_")

        var map: MutableMap<T, Any> = values
        for (key in tuple.slice(0 until tuple.lastIndex)) {
            map = map.computeIfAbsent(key) { mutableMapOf<T, Any>() } as MutableMap<T, Any>
        }
        map[tuple.last()] = provider(name)
    }

    return NamedTensor(keys = tensorKeys, values = values)
}
