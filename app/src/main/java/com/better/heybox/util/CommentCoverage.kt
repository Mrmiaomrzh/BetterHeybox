package com.better.heybox.util

import java.util.Collections
import java.util.IdentityHashMap

internal fun <T : Any> coveredComments(
    selectedParents: Collection<T>, comments: Collection<T>, parentOf: (T) -> T?
): Set<T> {
    val selected = Collections.newSetFromMap(IdentityHashMap<T, Boolean>())
    selected.addAll(selectedParents)
    val covered = Collections.newSetFromMap(IdentityHashMap<T, Boolean>())
    for (comment in comments) {
        var ancestor = parentOf(comment)
        while (ancestor != null) {
            if (ancestor in selected) {
                covered.add(comment)
                break
            }
            ancestor = parentOf(ancestor)
        }
    }
    return covered
}
