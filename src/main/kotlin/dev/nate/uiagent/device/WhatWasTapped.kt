package dev.nate.uiagent.device

import dev.nate.uiagent.LogicalElement

class WhatWasTapped(val words: Set<String>, val screenBeforeTheTap: List<LogicalElement>) {
    fun isReadBy(element: LogicalElement): Boolean = element.words.any { it in words }

    companion object {
        fun on(tapped: LogicalElement, screen: List<LogicalElement>): WhatWasTapped {
            val cellItIsIn = ancestorsOf(tapped, screen).firstOrNull { around -> around.resourceId?.let { id -> screen.count { it.resourceId == id } > 1 } == true }
            val read = listOfNotNull(tapped, cellItIsIn).flatMap { withAllInside(it, screen) }.flatMap { it.words }
            return WhatWasTapped(read.toSet(), screen)
        }

        private fun ancestorsOf(element: LogicalElement, screen: List<LogicalElement>): List<LogicalElement> =
            generateSequence(element) { inner -> inner.parentId?.let { parentId -> screen.firstOrNull { it.id == parentId } } }.drop(1).toList()

        private fun withAllInside(element: LogicalElement, screen: List<LogicalElement>): List<LogicalElement> =
            generateSequence(listOf(element)) { parents -> parents.map { it.id }.let { ids -> screen.filter { it.parentId in ids } }.ifEmpty { null } }
                .flatten()
                .toList()
    }
}
